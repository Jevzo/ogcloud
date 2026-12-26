package io.ogwars.cloud.api.auth

import io.ogwars.cloud.api.auth.mfa.EnabledUsersPasskeys
import io.ogwars.cloud.api.auth.mfa.LabelledCredentials
import io.ogwars.cloud.domain.store.RotatedTokenStore
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.service.SecretGenerator
import com.nimbusds.jose.jwk.source.JWKSource
import com.nimbusds.jose.proc.SecurityContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.JdbcOperations
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.jackson.SecurityJacksonModules
import org.springframework.security.oauth2.core.OAuth2Token
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtIssuerValidator
import org.springframework.security.oauth2.jwt.JwtTypeValidator
import org.springframework.security.oauth2.jwt.JwtValidators
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder
import org.springframework.security.oauth2.server.authorization.JdbcOAuth2AuthorizationConsentService
import org.springframework.security.oauth2.server.authorization.JdbcOAuth2AuthorizationService
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsentService
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService
import org.springframework.security.oauth2.server.authorization.client.JdbcRegisteredClientRepository
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings
import org.springframework.security.oauth2.server.authorization.token.DelegatingOAuth2TokenGenerator
import org.springframework.security.oauth2.server.authorization.token.JwtGenerator
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator
import org.springframework.security.web.webauthn.api.AuthenticatorSelectionCriteria
import org.springframework.security.web.webauthn.api.PublicKeyCredentialRpEntity
import org.springframework.security.web.webauthn.api.ResidentKeyRequirement
import org.springframework.security.web.webauthn.api.UserVerificationRequirement
import org.springframework.security.web.webauthn.jackson.WebauthnJacksonModule
import org.springframework.security.web.webauthn.management.JdbcPublicKeyCredentialUserEntityRepository
import org.springframework.security.web.webauthn.management.JdbcUserCredentialRepository
import org.springframework.security.web.webauthn.management.PublicKeyCredentialUserEntityRepository
import org.springframework.security.web.webauthn.management.UserCredentialRepository
import org.springframework.security.web.webauthn.management.WebAuthnRelyingPartyOperations
import org.springframework.security.web.webauthn.management.Webauthn4JRelyingPartyOperations
import org.springframework.transaction.support.TransactionOperations
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator
import java.security.SecureRandom
import java.time.Clock
import java.util.UUID

/** The OIDC provider's parts (D-0012): JDBC storage from V2, keys from Infisical, tokens per D-0090. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
class AuthorizationServerConfiguration {
    @Bean
    fun signingKeys(properties: AuthProperties): SigningKeys =
        SigningKeys.load(properties.signing.keysDir, properties.signing.activeKeyId)

    @Bean
    fun jwkSource(keys: SigningKeys): JWKSource<SecurityContext> = keys.jwkSource()

    @Bean
    fun jwtEncoder(jwks: JWKSource<SecurityContext>): JwtEncoder = NimbusJwtEncoder(jwks)

    @Bean
    fun jwtDecoder(
        jwks: JWKSource<SecurityContext>,
        properties: AuthProperties,
    ): JwtDecoder =
        NimbusJwtDecoder.withJwkSource(jwks).build().apply {
            setJwtValidator(
                JwtValidators.createDefaultWithValidators(
                    JwtIssuerValidator(properties.issuer.toString()),
                    JwtTypeValidator(TokenClaims.ACCESS_TOKEN_TYPE),
                    ApiAudienceValidator(),
                ),
            )
        }

    // Every endpoint sits under the paths the Gateway routes to the API (D-0098).
    @Bean
    fun authorizationServerSettings(properties: AuthProperties): AuthorizationServerSettings =
        AuthorizationServerSettings
            .builder()
            .issuer(properties.issuer.toString())
            .oidcUserInfoEndpoint("/oauth2/userinfo")
            .oidcLogoutEndpoint("/oauth2/logout")
            .build()

    @Bean
    fun registeredClientRepository(jdbc: JdbcOperations): RegisteredClientRepository =
        JdbcRegisteredClientRepository(jdbc)

    @Bean
    fun authorizationService(
        jdbc: JdbcOperations,
        clients: RegisteredClientRepository,
        rotated: RotatedTokenStore,
        clock: Clock,
        transactions: TransactionOperations,
        accounts: AccountEvents,
    ): OAuth2AuthorizationService {
        val stored = authorizationJson()
        val service =
            JdbcOAuth2AuthorizationService(jdbc, clients).apply {
                setAuthorizationRowMapper(
                    JdbcOAuth2AuthorizationService.JsonMapperOAuth2AuthorizationRowMapper(clients, stored),
                )
                setAuthorizationParametersMapper(
                    JdbcOAuth2AuthorizationService.JsonMapperOAuth2AuthorizationParametersMapper(stored),
                )
            }
        val rotation =
            RefreshTokenRotation(HashedTokens(service), rotated, clock, transactions) { id ->
                jdbc
                    .queryForList("select id from oauth2_authorization where id = ? for update", String::class.java, id)
                    .isNotEmpty()
            }
        return NoticedSignIns(rotation, transactions) { login ->
            val client = checkNotNull(clients.findById(login.registeredClientId)) { "Login ${login.id} has no client" }
            accounts.signedIn(UUID.fromString(login.principalName), client.clientId)
        }
    }

    /**
     * The JSON an authorization is stored in. Spring's defaults leave out WebAuthn's module, so the principal of a
     * passkey sign-in could be written but never read back, and its code exchange failed.
     */
    private fun authorizationJson(): JsonMapper {
        val webauthn = WebauthnJacksonModule()
        val allowed = BasicPolymorphicTypeValidator.builder().also(webauthn::configurePolymorphicTypeValidator)
        return JsonMapper
            .builder()
            .addModules(SecurityJacksonModules.getModules(javaClass.classLoader, allowed))
            .addModule(webauthn)
            .build()
    }

    @Bean
    fun authorizationConsentService(
        jdbc: JdbcOperations,
        clients: RegisteredClientRepository,
    ): OAuth2AuthorizationConsentService = JdbcOAuth2AuthorizationConsentService(jdbc, clients)

    @Bean
    fun tokenClaims(
        keys: SigningKeys,
        users: WebUserStore,
        permissions: UserPermissions,
    ): TokenClaims = TokenClaims(keys.activeKeyId, users, permissions)

    @Bean
    fun tokenGenerator(
        encoder: JwtEncoder,
        claims: TokenClaims,
        properties: AuthProperties,
        secrets: SecretGenerator,
        clock: Clock,
    ): OAuth2TokenGenerator<OAuth2Token> =
        DelegatingOAuth2TokenGenerator(
            JwtGenerator(encoder).apply {
                setJwtCustomizer(claims)
                setClock(clock)
            },
            RefreshTokens(properties.tokens, secrets, clock),
        )

    @Bean
    fun passwordEncoder(): PasswordEncoder = Passwords.encoder()

    @Bean
    fun secretCipher(
        properties: AuthProperties,
        random: SecureRandom,
    ): SecretCipher = SecretCipher.of(properties.totp, random)

    @Bean
    fun passkeyUsers(jdbc: JdbcOperations): PublicKeyCredentialUserEntityRepository =
        JdbcPublicKeyCredentialUserEntityRepository(jdbc)

    @Bean
    fun passkeyCredentials(
        jdbc: JdbcOperations,
        users: PublicKeyCredentialUserEntityRepository,
        accounts: AccountEvents,
    ): UserCredentialRepository =
        LabelledCredentials(JdbcUserCredentialRepository(jdbc)) { passkey ->
            val owner = checkNotNull(users.findById(passkey.userEntityUserId)) { "A passkey belongs to nobody" }
            accounts.passkeyAdded(UUID.fromString(owner.name), passkey.credentialId.toBase64UrlString())
        }

    /**
     * Passkeys belong to the public origin (D-0085, D-0098). One stands for two factors, so the device has to check
     * who holds it, with a PIN, a fingerprint or the like (D-0329).
     */
    @Bean
    fun passkeyOperations(
        users: PublicKeyCredentialUserEntityRepository,
        credentials: UserCredentialRepository,
        properties: AuthProperties,
        accounts: WebUserStore,
    ): WebAuthnRelyingPartyOperations {
        val relyingParty =
            PublicKeyCredentialRpEntity
                .builder()
                .name(RELYING_PARTY)
                .id(properties.issuer.host)
                .build()
        val origins = setOf(properties.issuer.toString())
        val operations =
            Webauthn4JRelyingPartyOperations(users, credentials, relyingParty, origins).apply {
                setCustomizeCreationOptions {
                    it.authenticatorSelection(
                        AuthenticatorSelectionCriteria
                            .builder()
                            .residentKey(ResidentKeyRequirement.REQUIRED)
                            .userVerification(UserVerificationRequirement.REQUIRED)
                            .build(),
                    )
                }
                setCustomizeRequestOptions { it.userVerification(UserVerificationRequirement.REQUIRED) }
            }
        return EnabledUsersPasskeys(operations, accounts)
    }

    private companion object {
        const val RELYING_PARTY = "OgCloud"
    }
}
