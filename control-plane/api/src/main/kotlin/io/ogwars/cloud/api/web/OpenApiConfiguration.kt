package io.ogwars.cloud.api.web

import io.ogwars.cloud.domain.user.ApiPermission
import io.swagger.v3.oas.models.Components
import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.oas.models.info.Info
import io.swagger.v3.oas.models.security.OAuthFlow
import io.swagger.v3.oas.models.security.OAuthFlows
import io.swagger.v3.oas.models.security.Scopes
import io.swagger.v3.oas.models.security.SecurityRequirement
import io.swagger.v3.oas.models.security.SecurityScheme
import io.swagger.v3.oas.models.servers.Server
import org.springdoc.core.customizers.OperationCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.AnnotatedElementUtils
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.method.HandlerMethod

/** The committed contracts/openapi/openapi.yaml is rendered from this (D-0011); nothing in it may vary per run. */
@Configuration(proxyBeanMethods = false)
class OpenApiConfiguration {
    @Bean
    fun openApi(): OpenAPI =
        OpenAPI()
            .info(Info().title("OgCloud API").version(API_VERSION))
            // Relative: the API is always served from the dashboard's own origin (D-0098).
            .servers(listOf(Server().url("/")))
            .components(Components().addSecuritySchemes(TOKEN, machineClients()))

    /** `<resource><Action>` ids such as `userList`, so the generated client gets unique, stable names (D-0096). */
    @Bean
    fun operationIds(): OperationCustomizer =
        OperationCustomizer { operation, handler ->
            val path =
                AnnotatedElementUtils
                    .findMergedAnnotation(
                        handler.beanType,
                        RequestMapping::class.java,
                    )?.path
                    ?.firstOrNull()
                    ?: error("${handler.beanType.simpleName} needs a class-level @RequestMapping path")
            operation.operationId(resourceName(path) + handler.method.name.replaceFirstChar(Char::uppercaseChar))
        }

    /** What a call needs, from the annotation that enforces it; an operation without words of its own fails the build. */
    @Bean
    fun operationAccess(): OperationCustomizer =
        OperationCustomizer { operation, handler ->
            checkNotNull(operation.summary) { "${handler.shortLogMessage} needs an @Operation summary" }
            access(handler).forEach { operation.addSecurityItem(SecurityRequirement().addList(TOKEN, it)) }
            if (handler.hasMethodAnnotation(OwnersOnly::class.java)) {
                operation.addExtension(OWNERS_ONLY, true)
                operation.description = listOfNotNull("Only owners can.", operation.description).joinToString(" ")
            }
            operation
        }

    /**
     * The scopes of each token that will do. None at all means no token: anybody may call it, or the sign-in pages'
     * session decides.
     */
    private fun access(handler: HandlerMethod): List<List<String>> =
        handler.getMethodAnnotation(Requires::class.java)?.scopes()?.map(::listOf)
            ?: if (handler.hasMethodAnnotation(AnyCaller::class.java)) listOf(emptyList()) else emptyList()

    private fun machineClients(): SecurityScheme {
        val scopes = Scopes()
        ApiPermission.entries.forEach { scopes.addString(it.scope, "") }
        return SecurityScheme()
            .type(SecurityScheme.Type.OAUTH2)
            .flows(OAuthFlows().clientCredentials(OAuthFlow().tokenUrl("/oauth2/token").scopes(scopes)))
    }

    companion object {
        private const val API_VERSION = "v1"
        private const val TOKEN = "accessToken"
        private const val OWNERS_ONLY = "x-owners-only"

        /** The singular, camel-case resource of a path: `/api/v1/oauth-clients` is `oauthClient`. */
        fun resourceName(path: String): String {
            val words = path.substringAfterLast('/').split('-')
            val camel = words.first() + words.drop(1).joinToString("") { it.replaceFirstChar(Char::uppercaseChar) }
            return if (camel.endsWith("s") && !camel.endsWith("ss")) camel.dropLast(1) else camel
        }
    }
}
