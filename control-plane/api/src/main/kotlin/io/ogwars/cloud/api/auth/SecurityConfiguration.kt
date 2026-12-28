package io.ogwars.cloud.api.auth

import io.ogwars.cloud.api.auth.login.LoginPages
import io.ogwars.cloud.api.auth.mfa.EnrollmentGate
import io.ogwars.cloud.api.auth.mfa.MfaEndpoints
import io.ogwars.cloud.api.auth.mfa.MfaGate
import io.ogwars.cloud.api.auth.mfa.MfaRequirements
import io.ogwars.cloud.api.auth.mfa.PasskeyRefusal
import io.ogwars.cloud.domain.common.OutageDetector
import io.ogwars.cloud.domain.store.WebUserStore
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.cache.support.NoOpCache
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.config.Customizer
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configurers.oauth2.server.authorization.OAuth2AuthorizationServerConfigurer
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.oauth2.core.OAuth2Token
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationServerMetadataClaimNames
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2RefreshTokenAuthenticationProvider
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenSingleUseRegistry
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.access.AccessDeniedHandlerImpl
import org.springframework.security.web.authentication.ExceptionMappingAuthenticationFailureHandler
import org.springframework.security.web.authentication.HttpMessageConverterAuthenticationSuccessHandler
import org.springframework.security.web.authentication.HttpStatusEntryPoint
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler
import org.springframework.security.web.context.SecurityContextHolderFilter
import org.springframework.security.web.csrf.CsrfException
import org.springframework.security.web.savedrequest.CookieRequestCache
import org.springframework.security.web.savedrequest.RequestCache
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import org.springframework.security.web.util.matcher.MediaTypeRequestMatcher
import org.springframework.security.web.util.matcher.OrRequestMatcher
import org.springframework.security.web.webauthn.authentication.WebAuthnAuthenticationFilter

/**
 * Three chains: the authorization server, the bearer-token API, and the login pages (D-0098, D-0083); one more in front
 * turns off what Spring serves and nobody uses.
 */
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

    /** None of OgCloud's clients uses them, and each checks a client's secret for whoever asks. */
    @Bean
    @Order(0)
    fun unusedEndpoints(
        http: HttpSecurity,
        settings: AuthorizationServerSettings,
    ): SecurityFilterChain =
        http
            .securityMatcher(
                settings.tokenIntrospectionEndpoint,
                settings.pushedAuthorizationRequestEndpoint,
                settings.deviceAuthorizationEndpoint,
                settings.deviceVerificationEndpoint,
            ).authorizeHttpRequests { it.anyRequest().denyAll() }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .csrf { it.disable() }
            .exceptionHandling { it.authenticationEntryPoint(HttpStatusEntryPoint(HttpStatus.NOT_FOUND)) }
            .build()

    @Bean
    @Order(1)
    fun authorizationServerChain(
        http: HttpSecurity,
        settings: AuthorizationServerSettings,
        clients: RegisteredClientRepository,
        tokens: OAuth2TokenGenerator<OAuth2Token>,
        mfa: MfaRequirements,
        resumed: RequestCache,
        users: WebUserStore,
    ): SecurityFilterChain {
        val authorizationServer = OAuth2AuthorizationServerConfigurer()
        val post = PathPatternRequestMatcher.withDefaults()
        val authorizationEndpoint = PathPatternRequestMatcher.withDefaults().matcher(settings.authorizationEndpoint)
        http
            .securityMatcher(authorizationServer.endpointsMatcher)
            .with(authorizationServer) { server ->
                server.tokenGenerator(tokens)
                server.oidc { oidc ->
                    oidc.providerConfigurationEndpoint { endpoint ->
                        endpoint.providerConfigurationCustomizer { it.claims(::describeWhatIsServed) }
                    }
                }
                server.authorizationServerMetadataEndpoint { endpoint ->
                    endpoint.authorizationServerMetadataCustomizer { it.claims(::describeWhatIsServed) }
                }
                server.authorizationEndpoint { endpoint ->
                    val answers = AuthorizationAnswers(checkNotNull(settings.issuer) { "The server needs an issuer" })
                    endpoint.authorizationResponseHandler(answers).errorResponseHandler(answers)
                }
                server.tokenEndpoint { endpoint ->
                    endpoint.authenticationProviders { providers ->
                        // Spring's own guard against reuse ends a login whose token is presented twice at once, which a
                        // reloaded page does; RefreshTokenRotation decides instead, with its grace (D-0312).
                        providers
                            .filterIsInstance<OAuth2RefreshTokenAuthenticationProvider>()
                            .single()
                            .setTokenSingleUseRegistry(OAuth2TokenSingleUseRegistry(NoOpCache("refresh-tokens")))
                    }
                }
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
            .addFilterAfter(OutdatedLoginGate(users), SecurityContextHolderFilter::class.java)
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
                // Creates the first owner with the setup token (D-0094).
                it.requestMatchers("$API_PATHS/v1/setup").permitAll()
                // EventSource sends no headers; the stream checks its single-use ticket instead (D-0105).
                it.requestMatchers(HttpMethod.GET, "$API_PATHS/v1/events").permitAll()
                // Neither does a browser that downloads by itself (D-0331).
                it.requestMatchers(HttpMethod.GET, "$API_PATHS/v1/template-downloads").permitAll()
                it.requestMatchers(HttpMethod.GET, "$API_PATHS/v1/case-files/*").permitAll()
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
        mfa: MfaRequirements,
        resumed: RequestCache,
        users: WebUserStore,
        dependencies: List<OutageDetector>,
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
            }.addFilterAfter(OutdatedLoginGate(users), SecurityContextHolderFilter::class.java)
            .addFilterAfter(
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
            .exceptionHandling { it.accessDeniedHandler(::expiredPage) }
            // Spring's /logout reaches the web app, not the API (D-0098); the dashboard posts this one (D-0227).
            .logout {
                it.logoutRequestMatcher(paths.matcher(HttpMethod.POST, LoginPages.LOGOUT_PATH))
                it.logoutSuccessHandler(HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT))
            }
            // The login pages register passkeys (D-0212).
            .webAuthn { it.disableDefaultRegistrationPage(true) }
            .build()
            .also { chain -> finishPasskeySignIns(chain, resumed, dependencies) }
    }

    private fun describeWhatIsServed(claims: MutableMap<String, Any>) {
        claims.keys.removeAll { name -> UNUSED_ENDPOINTS.any(name::startsWith) }
        claims[AuthorizationAnswers.ISSUER_SUPPORTED] = true
    }

    /** Spring's passkey sign-in looks for the resumed request in the session, whatever the chain uses. */
    private fun finishPasskeySignIns(
        chain: SecurityFilterChain,
        resumed: RequestCache,
        dependencies: List<OutageDetector>,
    ) = chain.filters.filterIsInstance<WebAuthnAuthenticationFilter>().single().run {
        setAuthenticationSuccessHandler(
            HttpMessageConverterAuthenticationSuccessHandler().apply { setRequestCache(resumed) },
        )
        setAuthenticationFailureHandler(PasskeyRefusal(dependencies))
    }

    private fun backToTheLoginPage() =
        ExceptionMappingAuthenticationFailureHandler().apply {
            setDefaultFailureUrl("${LoginPages.LOGIN_PAGE}?${LoginPages.REFUSED}")
            setExceptionMappings(
                mapOf(HeldBackException::class.java.name to "${LoginPages.LOGIN_PAGE}?${LoginPages.HELD_BACK}"),
            )
        }

    /** A page's form whose token is no longer good starts over; its scripts get the status and read a new token. */
    private fun expiredPage(
        request: HttpServletRequest,
        response: HttpServletResponse,
        denied: AccessDeniedException,
    ) = if (denied is CsrfException && FORMS.matches(request)) {
        response.sendRedirect("${LoginPages.LOGIN_PAGE}?${LoginPages.EXPIRED}")
    } else {
        REFUSAL.handle(request, response, denied)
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
        val REFUSAL = AccessDeniedHandlerImpl()

        // Browsers name HTML when they send a form; a script that names nothing takes anything.
        val FORMS = MediaTypeRequestMatcher(MediaType.TEXT_HTML).apply { setIgnoredMediaTypes(setOf(MediaType.ALL)) }
        val UNUSED_ENDPOINTS =
            listOf(
                OAuth2AuthorizationServerMetadataClaimNames.INTROSPECTION_ENDPOINT,
                OAuth2AuthorizationServerMetadataClaimNames.PUSHED_AUTHORIZATION_REQUEST_ENDPOINT,
                OAuth2AuthorizationServerMetadataClaimNames.DEVICE_AUTHORIZATION_ENDPOINT,
            )
    }
}
