package io.ogwars.cloud.api.auth

import io.ogwars.cloud.api.auth.login.LoginPages
import io.ogwars.cloud.api.auth.mfa.EnrollmentGate
import io.ogwars.cloud.api.auth.mfa.MfaEndpoints
import io.ogwars.cloud.api.auth.mfa.MfaGate
import io.ogwars.cloud.api.auth.mfa.MfaRequirements
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.config.Customizer
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configurers.oauth2.server.authorization.OAuth2AuthorizationServerConfigurer
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.oauth2.core.OAuth2Token
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.authentication.ExceptionMappingAuthenticationFailureHandler
import org.springframework.security.web.authentication.HttpMessageConverterAuthenticationSuccessHandler
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler
import org.springframework.security.web.context.SecurityContextHolderFilter
import org.springframework.security.web.savedrequest.CookieRequestCache
import org.springframework.security.web.savedrequest.RequestCache
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import org.springframework.security.web.util.matcher.MediaTypeRequestMatcher
import org.springframework.security.web.util.matcher.OrRequestMatcher
import org.springframework.security.web.webauthn.authentication.WebAuthnAuthenticationFilter

/** Three chains: the authorization server, the bearer-token API, and the login pages (D-0098, D-0083). */
@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {
    /**
     * What a login goes back to: an app's authorization request or the add-passkey page (D-0218). The browser keeps
     * it, since a session for every request nobody has signed in for yet would let anybody fill Valkey.
     */
    @Bean
    fun resumedRequests(settings: AuthorizationServerSettings): RequestCache {
        val paths = PathPatternRequestMatcher.withDefaults()
        return CookieRequestCache().apply {
            setRequestMatcher(
                OrRequestMatcher(
                    paths.matcher(HttpMethod.GET, settings.authorizationEndpoint),
                    paths.matcher(HttpMethod.GET, LoginPages.ADD_PASSKEY_PAGE),
                ),
            )
            setCookieCustomizer { it.setAttribute("SameSite", "Lax") }
        }
    }

    @Bean
    @Order(1)
    fun authorizationServerChain(
        http: HttpSecurity,
        settings: AuthorizationServerSettings,
        clients: RegisteredClientRepository,
        tokens: OAuth2TokenGenerator<OAuth2Token>,
        mfa: MfaRequirements,
        resumed: RequestCache,
    ): SecurityFilterChain {
        val authorizationServer = OAuth2AuthorizationServerConfigurer()
        val post = PathPatternRequestMatcher.withDefaults()
        val authorizationEndpoint = PathPatternRequestMatcher.withDefaults().matcher(settings.authorizationEndpoint)
        http
            .securityMatcher(authorizationServer.endpointsMatcher)
            .with(authorizationServer) { server ->
                server.tokenGenerator(tokens)
                server.oidc(Customizer.withDefaults())
                server.clientAuthentication { authentication ->
                    authentication.authenticationConverter(
                        PublicClientTokenRequests(
                            post.matcher(HttpMethod.POST, settings.tokenEndpoint),
                            post.matcher(HttpMethod.POST, settings.tokenRevocationEndpoint),
                        ),
                    )
                    authentication.authenticationProvider(PublicClientTokenRequests.Authenticator(clients))
                }
            }.authorizeHttpRequests { it.anyRequest().authenticated() }
            // Before the authorization endpoint issues a code (D-0097).
            .addFilterAfter(MfaGate(authorizationEndpoint, mfa, resumed), SecurityContextHolderFilter::class.java)
            // The OIDC user info endpoint takes the caller's access token.
            .oauth2ResourceServer { it.jwt(Customizer.withDefaults()) }
            .exceptionHandling {
                it.defaultAuthenticationEntryPointFor(
                    LoginUrlAuthenticationEntryPoint(LoginPages.LOGIN_PAGE),
                    MediaTypeRequestMatcher(MediaType.TEXT_HTML),
                )
            }
        return http.build()
    }

    @Bean
    @Order(2)
    fun apiChain(
        http: HttpSecurity,
        tokens: JwtAuthenticationConverter,
    ): SecurityFilterChain =
        http
            .securityMatcher("$API_PATHS/**")
            .authorizeHttpRequests {
                it.requestMatchers(HttpMethod.GET, "$API_PATHS/openapi", "$API_PATHS/openapi.yaml").permitAll()
                // Creates the first owner with the setup token (D-0094).
                it.requestMatchers("$API_PATHS/v1/setup").permitAll()
                // EventSource sends no headers; the stream checks its single-use ticket instead (D-0105).
                it.requestMatchers(HttpMethod.GET, "$API_PATHS/v1/events").permitAll()
                it.anyRequest().authenticated()
            }.oauth2ResourceServer { it.jwt { jwt -> jwt.jwtAuthenticationConverter(tokens) } }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            // Bearer tokens only: no cookie authenticates an API call, so there is nothing to forge.
            .csrf { it.disable() }
            .build()

    @Bean
    @Order(3)
    fun loginChain(
        http: HttpSecurity,
        properties: AuthProperties,
        mfa: MfaRequirements,
        resumed: RequestCache,
    ): SecurityFilterChain {
        val paths = PathPatternRequestMatcher.withDefaults()
        return http
            .authorizeHttpRequests {
                it.requestMatchers("/actuator/health/**", "/actuator/prometheus", "/error").permitAll()
                // The page with its state and assets is open, and the rest needs a login session (D-0212).
                it
                    .requestMatchers(HttpMethod.GET, LoginPages.LOGIN_PAGE, LoginPages.STATE_PATH, LoginPages.ASSETS)
                    .permitAll()
                // Spring's passkey removal skips the password (D-0217) and the owner's last factor (D-0097);
                // passkeys are removed through /api/v1/me/passkeys only.
                it.requestMatchers(HttpMethod.DELETE, "/webauthn/register/**").denyAll()
                it.anyRequest().authenticated()
            }.addFilterAfter(
                EnrollmentGate(
                    OrRequestMatcher(
                        paths.matcher("/webauthn/register/**"),
                        paths.matcher("${MfaEndpoints.PATH}/totp-setup"),
                    ),
                    mfa,
                ),
                SecurityContextHolderFilter::class.java,
            )
            // Adding a passkey waits for the second factor, like an app's authorization request (D-0218).
            .addFilterAfter(
                MfaGate(paths.matcher(HttpMethod.GET, LoginPages.ADD_PASSKEY_PAGE), mfa, resumed),
                SecurityContextHolderFilter::class.java,
            ).formLogin { it.loginPage(LoginPages.LOGIN_PAGE).failureHandler(backToTheLoginPage()).permitAll() }
            // Spring's /logout reaches the web app, not the API (D-0098); the dashboard posts this one (D-0227).
            .logout {
                it.logoutRequestMatcher(paths.matcher(HttpMethod.POST, LoginPages.LOGOUT_PATH))
                it.logoutSuccessHandler(HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT))
            }
            // Passkeys belong to the public origin (D-0085, D-0098); the login pages register them (D-0212).
            .webAuthn {
                it.rpName(RELYING_PARTY)
                it.rpId(properties.issuer.host)
                it.allowedOrigins(properties.issuer.toString())
                it.disableDefaultRegistrationPage(true)
            }.build()
            .also { chain -> resumeAfterPasskeys(chain, resumed) }
    }

    /** Spring's passkey sign-in looks for the resumed request in the session, whatever the chain uses. */
    private fun resumeAfterPasskeys(
        chain: SecurityFilterChain,
        resumed: RequestCache,
    ) = chain.filters.filterIsInstance<WebAuthnAuthenticationFilter>().single().setAuthenticationSuccessHandler(
        HttpMessageConverterAuthenticationSuccessHandler().apply { setRequestCache(resumed) },
    )

    private fun backToTheLoginPage() =
        ExceptionMappingAuthenticationFailureHandler().apply {
            setDefaultFailureUrl("${LoginPages.LOGIN_PAGE}?${LoginPages.REFUSED}")
            setExceptionMappings(
                mapOf(HeldBackException::class.java.name to "${LoginPages.LOGIN_PAGE}?${LoginPages.HELD_BACK}"),
            )
        }

    /** The access token's permissions become authorities without a prefix, e.g. `groups:write` (D-0092). */
    @Bean
    fun jwtAuthenticationConverter(): JwtAuthenticationConverter =
        JwtAuthenticationConverter().apply {
            setJwtGrantedAuthoritiesConverter(
                JwtGrantedAuthoritiesConverter().apply {
                    setAuthoritiesClaimName(TokenClaims.PERMISSIONS_CLAIM)
                    setAuthorityPrefix("")
                },
            )
        }

    private companion object {
        const val API_PATHS = "/api"
        const val RELYING_PARTY = "OgCloud"
    }
}
