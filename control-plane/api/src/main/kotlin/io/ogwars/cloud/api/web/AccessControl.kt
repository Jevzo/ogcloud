package io.ogwars.cloud.api.web

import io.ogwars.cloud.api.audit.CurrentActor
import io.ogwars.cloud.domain.audit.ActorType
import io.ogwars.cloud.domain.store.UserPresence
import io.ogwars.cloud.domain.user.ApiPermission
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.context.annotation.Configuration
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.method.HandlerMethod
import org.springframework.web.servlet.HandlerInterceptor
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import java.util.UUID

/** The permission an API handler needs (D-0092), one of them when it names several. */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class Requires(
    vararg val anyOf: ApiPermission,
)

fun Requires.scopes(): List<String> = anyOf.map(ApiPermission::scope)

/** Any caller with a valid access token, e.g. for their own profile. */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class AnyCaller

/** No access token; the security chain must permit the path as well. */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class Anonymous

/** Tells the contract's readers that only owners may, and so no machine client. The service is what refuses the others. */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class OwnersOnly

/** The permissions the caller's access token grants (D-0092). */
fun callerPermissions(): Set<String> =
    SecurityContextHolder
        .getContext()
        .authentication
        ?.authorities
        .orEmpty()
        .mapNotNull { it.authority }
        .toSet()

/** Fails closed: an API handler that declares none of [Requires], [AnyCaller] or [Anonymous] is refused. */
@Component
class PermissionInterceptor : HandlerInterceptor {
    override fun preHandle(
        request: HttpServletRequest,
        response: HttpServletResponse,
        handler: Any,
    ): Boolean {
        if (handler !is HandlerMethod) return true
        val required = handler.getMethodAnnotation(Requires::class.java)
        if (required != null) {
            val scopes = required.scopes()
            if (scopes.none(callerPermissions()::contains)) {
                throw AccessDeniedException("Requires ${scopes.joinToString(" or ")}")
            }
        } else if (!handler.hasMethodAnnotation(AnyCaller::class.java) &&
            !handler.hasMethodAnnotation(Anonymous::class.java)
        ) {
            throw AccessDeniedException("${handler.shortLogMessage} declares no permission")
        }
        return true
    }
}

/** Notes that somebody who works on cases is at the dashboard, so the ones they hold stay theirs (D-0363). */
@Component
class PresenceInterceptor(
    private val presence: UserPresence,
    private val actors: CurrentActor,
) : HandlerInterceptor {
    override fun preHandle(
        request: HttpServletRequest,
        response: HttpServletResponse,
        handler: Any,
    ): Boolean {
        if (ApiPermission.MODERATION_WRITE.scope in callerPermissions()) {
            val actor = actors.current()
            if (actor.type == ActorType.USER) presence.seen(UUID.fromString(actor.id))
        }
        return true
    }
}

@Configuration(proxyBeanMethods = false)
class AccessConfiguration(
    private val permissions: PermissionInterceptor,
    private val presence: PresenceInterceptor,
) : WebMvcConfigurer {
    override fun addInterceptors(registry: InterceptorRegistry) {
        registry.addInterceptor(permissions).addPathPatterns("/api/v1/**")
        registry.addInterceptor(presence).addPathPatterns("/api/v1/**")
    }
}
