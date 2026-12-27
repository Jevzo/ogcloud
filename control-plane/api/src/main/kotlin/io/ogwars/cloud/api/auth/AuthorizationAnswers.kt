package io.ogwars.cloud.api.auth

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.security.core.AuthenticationException
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationException
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken
import org.springframework.security.web.DefaultRedirectStrategy
import org.springframework.security.web.authentication.AuthenticationFailureHandler
import org.springframework.security.web.authentication.AuthenticationSuccessHandler
import org.springframework.web.util.UriComponentsBuilder
import org.springframework.web.util.UriUtils

/**
 * Spring's answers to an app's authorization request with the network's own name added (RFC 9207), since an app that
 * knows several networks could otherwise be handed the answer of another one (D-0348).
 */
class AuthorizationAnswers(
    private val issuer: String,
) : AuthenticationSuccessHandler,
    AuthenticationFailureHandler {
    private val redirects = DefaultRedirectStrategy()

    override fun onAuthenticationSuccess(
        request: HttpServletRequest,
        response: HttpServletResponse,
        authentication: Authentication,
    ) {
        val answered = authentication as OAuth2AuthorizationCodeRequestAuthenticationToken
        val code = checkNotNull(answered.authorizationCode) { "An authorization without a code" }
        val app = checkNotNull(answered.redirectUri) { "An authorization without an app to go back to" }
        val location = location(app, answered.state, mapOf(OAuth2ParameterNames.CODE to code.tokenValue))
        redirects.sendRedirect(request, response, location)
    }

    override fun onAuthenticationFailure(
        request: HttpServletRequest,
        response: HttpServletResponse,
        exception: AuthenticationException,
    ) {
        val refused = exception as OAuth2AuthorizationCodeRequestAuthenticationException
        val asked = refused.authorizationCodeRequestAuthentication
        val app = asked?.redirectUri
        if (app.isNullOrBlank()) {
            // Spring checked the address and does not trust it, so the answer stays here.
            response.sendError(HttpStatus.BAD_REQUEST.value(), refused.error.toString())
            return
        }
        val reason =
            mapOf(
                OAuth2ParameterNames.ERROR to refused.error.errorCode,
                OAuth2ParameterNames.ERROR_DESCRIPTION to refused.error.description,
                OAuth2ParameterNames.ERROR_URI to refused.error.uri,
            )
        redirects.sendRedirect(request, response, location(app, asked.state, reason))
    }

    private fun location(
        app: String,
        state: String?,
        answer: Map<String, String?>,
    ): String {
        val location = UriComponentsBuilder.fromUriString(app)
        (answer + mapOf(OAuth2ParameterNames.STATE to state, ISSUER to issuer))
            .filterValues { !it.isNullOrBlank() }
            .forEach { (name, value) -> location.queryParam(name, UriUtils.encode(value.orEmpty(), Charsets.UTF_8)) }
        return location.build(true).toUriString()
    }

    companion object {
        /** Tells apps in the server's metadata that [ISSUER] is always there. */
        const val ISSUER_SUPPORTED = "authorization_response_iss_parameter_supported"
        private const val ISSUER = "iss"
    }
}
