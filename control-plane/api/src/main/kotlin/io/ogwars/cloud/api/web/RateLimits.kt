package io.ogwars.cloud.api.web

import io.ogwars.cloud.api.auth.SessionConfiguration
import io.ogwars.cloud.api.auth.login.LoginPages
import io.ogwars.cloud.api.auth.mfa.MfaEndpoints
import io.ogwars.cloud.domain.store.RateLimit
import io.ogwars.cloud.domain.store.RateLimiter
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterProperties
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import org.springframework.security.web.util.matcher.AndRequestMatcher
import org.springframework.security.web.util.matcher.OrRequestMatcher
import org.springframework.security.web.util.matcher.ParameterRequestMatcher
import org.springframework.security.web.util.matcher.RequestMatcher
import org.springframework.web.filter.OncePerRequestFilter
import java.net.Inet6Address
import java.net.InetAddress
import java.time.Clock
import java.time.Duration

/** `ogcloud.rate-limits.*`, per client address but for [sessions] and [account] (D-0086, D-0097). */
@ConfigurationProperties("ogcloud.rate-limits")
data class RateLimitProperties(
    /** Sign-in, second factor, token, setup, passkey, password-change and Minecraft-link endpoints. */
    val auth: RateLimit = RateLimit(capacity = 20, perMinute = 10),
    /** Token refreshes, which every page load and new tab of an app makes, and sign-outs (D-0233). */
    val refresh: RateLimit = RateLimit(capacity = 60, perMinute = 60),
    /** Loading the sign-in pages and their state, and whatever else may start a login session (D-0222). */
    val pages: RateLimit = RateLimit(capacity = 60, perMinute = 60),
    /**
     * What may start a login session, from everybody together: sessions live in Valkey beside the whole network's state,
     * and an attacker has more addresses than any limit per address allows for. Past it nobody signs in for a moment.
     */
    val sessions: RateLimit = RateLimit(capacity = 1200, perMinute = 1200),
    val api: RateLimit = RateLimit(capacity = 600, perMinute = 600),
    /** Wrong passwords, and wrong codes, in a row at one account, whatever addresses they come from (D-0293). */
    val account: RateLimit = RateLimit(capacity = 10, perMinute = 1),
)

/** Whole seconds for a Retry-After header, rounded up so that a client that waits them is let through. */
fun Duration.retryAfterSeconds(): Long = plusSeconds(1).minusNanos(1).toSeconds()

/** Answers 429 once a client used up its bucket; its address is the real one behind trusted proxies. */
class RateLimitFilter(
    private val limiter: () -> RateLimiter,
    private val limits: RateLimitProperties,
    private val clock: Clock,
) : OncePerRequestFilter() {
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        if (ASSETS.matches(request)) {
            chain.doFilter(request, response)
            return
        }
        val (bucket, limit) =
            when {
                REFRESH.matches(request) -> REFRESH_BUCKET to limits.refresh
                SIGN_IN.matches(request) -> AUTH_BUCKET to limits.auth
                SIGN_IN_PAGES.matches(request) -> PAGES_BUCKET to limits.pages
                else -> API_BUCKET to limits.api
            }
        var decision = limiter().tryAcquire(bucket, clientOf(request.remoteAddr), limit, clock.instant())
        if (decision.allowed && (bucket == PAGES_BUCKET || SIGN_IN_FORMS.matches(request))) {
            decision = limiter().tryAcquire(SESSIONS_BUCKET, EVERYBODY, limits.sessions, clock.instant())
        }
        if (decision.allowed) {
            chain.doFilter(request, response)
            return
        }
        val seconds = decision.retryAfter.retryAfterSeconds()
        response.setHeader(HttpHeaders.RETRY_AFTER, seconds.toString())
        val form = SENT_BY_A_PAGE.entries.find { it.key.matches(request) }
        if (form != null) {
            response.sendRedirect("${form.value}?${LoginPages.LIMITED}")
            return
        }
        response.status = HttpStatus.TOO_MANY_REQUESTS.value()
        response.contentType = MediaType.APPLICATION_PROBLEM_JSON_VALUE
        response.writer.write(
            """{"status":429,"title":"Too Many Requests","detail":"Too many requests in a short time. Try again in $seconds seconds."}""",
        )
    }

    /** An IPv6 connection comes with 2^64 addresses of one network, so the network is the client. */
    private fun clientOf(address: String): String {
        val parsed = runCatching { InetAddress.ofLiteral(address) }.getOrNull() ?: return address
        if (parsed !is Inet6Address) return parsed.hostAddress
        return InetAddress.getByAddress(parsed.address.copyOf(IPV6_NETWORK_BYTES).copyOf(IPV6_BYTES)).hostAddress
    }

    companion object {
        private const val IPV6_NETWORK_BYTES = 8
        private const val IPV6_BYTES = 16
        const val AUTH_BUCKET = "auth"
        const val REFRESH_BUCKET = "refresh"
        const val PAGES_BUCKET = "pages"
        const val API_BUCKET = "api"
        const val SESSIONS_BUCKET = "sessions"
        private const val EVERYBODY = "all"
        private val paths = PathPatternRequestMatcher.withDefaults()

        val SIGN_IN: RequestMatcher =
            OrRequestMatcher(
                // What a brute force sends is a POST (D-0212); the totp-setup GET creates a pending secret.
                paths.matcher(HttpMethod.POST, "/login"),
                paths.matcher(HttpMethod.POST, "/login/**"),
                paths.matcher("/login/mfa/totp-setup"),
                paths.matcher("/webauthn/**"),
                paths.matcher("/oauth2/authorize"),
                paths.matcher(HttpMethod.POST, "/oauth2/token"),
                paths.matcher(HttpMethod.POST, "/oauth2/revoke"),
                paths.matcher(HttpMethod.POST, "/api/v1/setup"),
                paths.matcher("/api/v1/me/password"),
                paths.matcher("/api/v1/me/totp/**"),
                // Removing a passkey checks the password (D-0217).
                paths.matcher(HttpMethod.DELETE, "/api/v1/me/passkeys/*"),
                paths.matcher(HttpMethod.POST, "/api/v1/me/minecraft-link/**"),
            )

        /**
         * An app's refresh and sign-out present a random rotating token, nothing to guess, so they have a looser bucket
         * (D-0233). A request that brings a client secret stays strict: the secret is checked first and could be guessed.
         */
        val REFRESH: RequestMatcher =
            AndRequestMatcher(
                OrRequestMatcher(
                    AndRequestMatcher(
                        paths.matcher(HttpMethod.POST, "/oauth2/token"),
                        ParameterRequestMatcher("grant_type", "refresh_token"),
                    ),
                    paths.matcher(HttpMethod.POST, "/oauth2/revoke"),
                ),
                RequestMatcher { it.getParameter("client_secret") == null && it.getHeader("Authorization") == null },
            )

        /**
         * What may start a login session (D-0222): the sign-in pages with their state, and any request but a GET, whose
         * check for a CSRF token starts one. The other GETs, such as the discovery document, start none.
         */
        val SIGN_IN_PAGES: RequestMatcher =
            OrRequestMatcher(
                paths.matcher("/login/**"),
                AndRequestMatcher(
                    OrRequestMatcher(SessionConfiguration.SIGN_IN_ROOTS.map { paths.matcher("$it/**") }),
                    RequestMatcher { it.method != HttpMethod.GET.name() },
                ),
            )

        // These keep a CSRF token or a passkey's challenge in the session.
        private val SIGN_IN_FORMS: RequestMatcher =
            OrRequestMatcher(paths.matcher("/login/**"), paths.matcher("/webauthn/**"))

        private val WANTS_A_PAGE =
            RequestMatcher { it.getHeader(HttpHeaders.ACCEPT).orEmpty().contains(MediaType.TEXT_HTML_VALUE) }

        /** The sign-in's forms, by the page each came from: a browser shows its user whatever they answer. */
        private val SENT_BY_A_PAGE =
            mapOf(
                paths.matcher(HttpMethod.POST, LoginPages.LOGIN_PAGE) to LoginPages.LOGIN_PAGE,
                paths.matcher(HttpMethod.POST, "${MfaEndpoints.PATH}/*") to MfaEndpoints.PATH,
            ).mapKeys { (form, _) -> AndRequestMatcher(form, WANTS_A_PAGE) }

        // The pages' hashed scripts, styles and fonts: static, cached for a year, never limited.
        private val ASSETS: RequestMatcher = paths.matcher(HttpMethod.GET, LoginPages.ASSETS)
    }
}

@Configuration(proxyBeanMethods = false)
class RateLimitConfiguration {
    /**
     * Ahead of Spring Security, so brute force never reaches the password check. Filters are built while the web
     * server starts, so the limiter, and with it the Valkey connection, is looked up on first use.
     */
    @Bean
    fun rateLimitFilter(
        limiters: ObjectProvider<RateLimiter>,
        limits: RateLimitProperties,
        clock: Clock,
    ): FilterRegistrationBean<RateLimitFilter> =
        FilterRegistrationBean(RateLimitFilter(limiters::getObject, limits, clock)).apply {
            // Before the body limit too, so refused bodies count.
            order = SecurityFilterProperties.DEFAULT_FILTER_ORDER - 2
        }
}
