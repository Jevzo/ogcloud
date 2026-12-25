package io.ogwars.cloud.api.auth

import io.ogwars.cloud.livestate.ValkeyConnections
import io.ogwars.cloud.livestate.ValkeyKeys
import io.ogwars.cloud.livestate.ValkeyProperties
import io.lettuce.core.resource.ClientResources
import jakarta.servlet.Filter
import jakarta.servlet.http.HttpServletRequest
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.data.redis.connection.RedisSentinelConfiguration
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory
import org.springframework.security.core.session.SessionRegistry
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import org.springframework.security.web.util.matcher.AndRequestMatcher
import org.springframework.security.web.util.matcher.NegatedRequestMatcher
import org.springframework.security.web.util.matcher.OrRequestMatcher
import org.springframework.security.web.util.matcher.RequestMatcher
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.Session
import org.springframework.session.config.SessionRepositoryCustomizer
import org.springframework.session.data.redis.RedisIndexedSessionRepository
import org.springframework.session.security.SpringSessionBackedSessionRegistry
import org.springframework.session.web.http.SessionRepositoryFilter

/** Login sessions in Valkey, shared by every API replica and indexed by user (D-0091, D-0095). */
@Configuration(proxyBeanMethods = false)
class SessionConfiguration {
    /** Built from `ogcloud.valkey.*`, so Sentinel, ACL and TLS settings live in one place. */
    @Bean
    fun redisConnectionFactory(
        properties: ValkeyProperties,
        resources: ClientResources,
    ): LettuceConnectionFactory {
        val settings = properties.toSettings()
        val client =
            LettuceClientConfiguration
                .builder()
                .commandTimeout(settings.timeout)
                .clientOptions(ValkeyConnections.clientOptions(settings))
                .clientResources(resources)
                .apply { if (settings.tls != null) useSsl() }
                .build()
        val configuration = LettuceConnectionFactory.createRedisConfiguration(ValkeyConnections.uri(settings))
        // Spring takes only the Sentinels' password from the URI; they refuse the default user, so it needs ours too.
        if (configuration is RedisSentinelConfiguration) configuration.sentinelUsername = settings.username
        return LettuceConnectionFactory(configuration, client)
    }

    @Bean
    fun webSessionNamespace(): SessionRepositoryCustomizer<RedisIndexedSessionRepository> =
        SessionRepositoryCustomizer { repository ->
            repository.setRedisKeyNamespace(ValkeyKeys.WEB_SESSION_NAMESPACE)
            RepairingSessionMapper.install(repository, ValkeyKeys.WEB_SESSION_NAMESPACE)
        }

    /** Lets OIDC logout find a user's sessions on any replica (D-0095). */
    @Bean
    fun sessionRegistry(sessions: FindByIndexNameSessionRepository<out Session>): SessionRegistry =
        SpringSessionBackedSessionRegistry(sessions)

    companion object {
        /** The paths that may start a login session, each with everything below it. */
        val SIGN_IN_ROOTS = listOf("/login", "/oauth2", "/webauthn", "/.well-known")

        private val paths = PathPatternRequestMatcher.withDefaults()

        /**
         * Only the sign-in paths read, create or extend a login session (D-0220): the dashboard's API calls and token
         * requests carry the cookie too and would keep a login session alive while it is open.
         */
        private val SIGNING_IN: RequestMatcher =
            AndRequestMatcher(
                OrRequestMatcher(SIGN_IN_ROOTS.map { paths.matcher("$it/**") }),
                NegatedRequestMatcher(
                    OrRequestMatcher(paths.matcher("/oauth2/token"), paths.matcher("/oauth2/revoke")),
                ),
            )

        /** Goes around Spring Session's filter everywhere else. */
        @Bean
        @JvmStatic
        fun sessionOnlyWhileSigningIn(): BeanPostProcessor =
            object : BeanPostProcessor {
                override fun postProcessAfterInitialization(
                    bean: Any,
                    beanName: String,
                ): Any {
                    if (bean !is SessionRepositoryFilter<*>) return bean
                    return Filter { request, response, chain ->
                        val signingIn = SIGNING_IN.matches(request as HttpServletRequest)
                        if (signingIn) bean.doFilter(request, response, chain) else chain.doFilter(request, response)
                    }
                }
            }
    }
}
