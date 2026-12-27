package io.ogwars.cloud.api.auth

import io.ogwars.cloud.apitest.ApiTest
import io.ogwars.cloud.apitest.OAuthHttp
import io.ogwars.cloud.apitest.TEST_GRAFANA_REDIRECT
import io.ogwars.cloud.apitest.TEST_GRAFANA_SECRET
import io.ogwars.cloud.apitest.TEST_ISSUER
import io.ogwars.cloud.apitest.TestSigningKeys
import io.ogwars.cloud.apitest.TestUsers
import io.ogwars.cloud.domain.common.sha256Hex
import io.ogwars.cloud.domain.store.RotatedTokenStore
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.domain.user.BuiltInRole
import io.ogwars.cloud.domain.user.WebUser
import io.ogwars.cloud.livestate.ValkeyConnection
import io.ogwars.cloud.livestate.ValkeyKeys
import com.nimbusds.jose.JOSEObjectType
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jwt.SignedJWT
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldStartWith
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.ClientAuthenticationMethod
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CompletableFuture

@ApiTest
class AuthorizationServerTest(
    @LocalServerPort port: Int,
    @Autowired private val users: WebUserStore,
    @Autowired private val passwords: PasswordEncoder,
    @Autowired private val clients: RegisteredClientRepository,
    @Autowired private val decoder: JwtDecoder,
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val valkey: ValkeyConnection,
    @Autowired private val authorizations: OAuth2AuthorizationService,
    @Autowired private val logins: Logins,
    @Autowired private val rotated: RotatedTokenStore,
) {
    private val oauth = OAuthHttp(port)
    private val testUsers = TestUsers(users, passwords)
    private val verifier = "a-pkce-verifier-that-is-long-enough-for-rfc-7636-${UUID.randomUUID()}"

    @Test
    fun `the dashboard logs in with PKCE and its token carries the role's permissions`() {
        val user = user(BuiltInRole.MODERATOR)

        val tokens = login(user)

        val jwt = decoder.decode(tokens.accessToken)
        jwt.headers["kid"] shouldBe TestSigningKeys.CURRENT
        jwt.headers["typ"] shouldBe "at+jwt"
        jwt.issuer.toString() shouldBe TEST_ISSUER
        jwt.subject shouldBe user.id.toString()
        jwt.getClaimAsString(TokenClaims.ACTOR_CLAIM) shouldBe "user:${user.id}"
        jwt.getClaimAsStringList(TokenClaims.PERMISSIONS_CLAIM) shouldContainExactly
            BuiltInRole.MODERATOR.permissions
                .map { it.scope }
                .sorted()
        tokens.refreshToken.shouldNotBeNull()
        tokens.idToken.shouldNotBeNull()
        // The login session lives in Valkey, so any replica can finish the flow (D-0091).
        valkey.sync().keys("${ValkeyKeys.WEB_SESSION_NAMESPACE}:sessions:*").shouldNotBeEmpty()
    }

    @Test
    fun `refresh tokens rotate, and presenting a rotated one ends the whole login`() {
        val first = login(user(BuiltInRole.VIEWER))

        val second = oauth.tokens(oauth.refresh(FirstPartyClients.WEB, refreshOf(first)))
        second.refreshToken shouldNotBe first.refreshToken
        swappedAgo(refreshOf(first), Duration.ofSeconds(31))

        val replay = oauth.refresh(FirstPartyClients.WEB, refreshOf(first))
        replay.statusCode() shouldBe BAD_REQUEST
        oauth.error(replay) shouldBe "invalid_grant"
        oauth.refresh(FirstPartyClients.WEB, refreshOf(second)).statusCode() shouldBe BAD_REQUEST
    }

    // The page was left before the answer arrived, so the browser still holds the old token (D-0312).
    @Test
    fun `a refresh repeated within 30 seconds goes on with the login`() {
        val first = login(user(BuiltInRole.VIEWER))
        oauth.tokens(oauth.refresh(FirstPartyClients.WEB, refreshOf(first)))

        val again = oauth.tokens(oauth.refresh(FirstPartyClients.WEB, refreshOf(first)))

        oauth.tokens(oauth.refresh(FirstPartyClients.WEB, refreshOf(again))).accessToken.shouldNotBeNull()
    }

    // A reloaded page presents the token while the API still answers the page that is gone (D-0312).
    @Test
    fun `the same refresh token presented twice at the same moment goes on with the login`() {
        var token = refreshOf(login(user(BuiltInRole.VIEWER)))

        repeat(PARALLEL_ROUNDS) {
            val presented = token
            val answers =
                (1..2)
                    .map { CompletableFuture.supplyAsync { oauth.refresh(FirstPartyClients.WEB, presented) } }
                    .map { it.get() }

            answers.map { it.statusCode() } shouldBe listOf(OK, OK)
            token = refreshOf(oauth.tokens(answers.last()))
        }
    }

    // A copy of the database or of its backup must not sign anybody in (D-0329).
    @Test
    fun `the database holds hashes of the tokens, which open nothing`() {
        val user = user(BuiltInRole.VIEWER)
        val tokens = login(user)

        val stored =
            jdbc
                .sql(
                    "select access_token_value, refresh_token_value from oauth2_authorization " +
                        "where principal_name = :user",
                ).param("user", user.id.toString())
                .query()
                .singleRow()

        stored["access_token_value"] shouldBe "sha256:${sha256Hex(tokens.accessToken)}"
        stored["refresh_token_value"] shouldBe "sha256:${sha256Hex(refreshOf(tokens))}"
        val fromTheCopy = stored["refresh_token_value"] as String
        oauth.refresh(FirstPartyClients.WEB, fromTheCopy).statusCode() shouldBe BAD_REQUEST
        oauth.revoke(FirstPartyClients.WEB, fromTheCopy)
        oauth.getWithToken("/oauth2/userinfo", tokens.accessToken).statusCode() shouldBe OK
        oauth.refresh(FirstPartyClients.WEB, refreshOf(tokens)).statusCode() shouldBe OK
    }

    @Test
    fun `signing out with a refresh token swapped a moment ago ends the login`() {
        val first = login(user(BuiltInRole.VIEWER))
        val second = oauth.tokens(oauth.refresh(FirstPartyClients.WEB, refreshOf(first)))

        oauth.revoke(FirstPartyClients.WEB, refreshOf(first)).statusCode() shouldBe OK

        oauth.refresh(FirstPartyClients.WEB, refreshOf(second)).statusCode() shouldBe BAD_REQUEST
    }

    private fun swappedAgo(
        token: String,
        age: Duration,
    ) {
        val hash = sha256Hex(token)
        val swapped = rotated.find(hash).shouldNotBeNull()
        rotated.remember(hash, swapped.copy(rotatedAt = swapped.rotatedAt.minus(age)), Duration.ofMinutes(5))
    }

    @Test
    fun `a revoked refresh token cannot be used, and its login is gone`() {
        val user = user(BuiltInRole.VIEWER)
        val tokens = login(user)

        oauth.revoke(FirstPartyClients.WEB, refreshOf(tokens)).statusCode() shouldBe OK

        oauth.refresh(FirstPartyClients.WEB, refreshOf(tokens)).statusCode() shouldBe BAD_REQUEST
        logins.stored(user.id) shouldBe emptyList()
    }

    @Test
    fun `a code presented twice ends the login it opened`() {
        val user = user(BuiltInRole.VIEWER)
        val callback = oauth.authorize(FirstPartyClients.WEB, WEB_REDIRECT, user.username, PASSWORD, verifier)
        val code = oauth.codeFrom(callback)
        oauth.exchange(FirstPartyClients.WEB, code, WEB_REDIRECT, verifier)

        oauth.exchangeResponse(FirstPartyClients.WEB, code, WEB_REDIRECT, verifier).statusCode() shouldBe BAD_REQUEST

        logins.stored(user.id) shouldBe emptyList()
    }

    // The refresh read the login just before an admin ended it, and stores its new tokens just after.
    @Test
    fun `a refresh in flight does not bring a revoked login back`() {
        val user = user(BuiltInRole.VIEWER)
        val token = refreshOf(login(user))
        val inFlight = authorizations.findByToken(token, OAuth2TokenType.REFRESH_TOKEN).shouldNotBeNull()

        logins.revokeUser(user.id)

        shouldThrow<OAuth2AuthenticationException> { authorizations.save(inFlight) }.error.errorCode shouldBe
            "invalid_grant"
        logins.signedIn(user.id) shouldBe emptyList()
    }

    @Test
    fun `a disabled user cannot refresh`() {
        val user = user(BuiltInRole.ADMIN)
        val tokens = login(user)

        jdbc.sql("update web_users set enabled = false where id = :id").param("id", user.id).update()

        oauth.error(oauth.refresh(FirstPartyClients.WEB, refreshOf(tokens))) shouldBe "invalid_grant"
    }

    @Test
    fun `the desktop app may receive the code on any loopback port`() {
        val user = user(BuiltInRole.VIEWER)
        val redirect = "http://127.0.0.1:49152/callback"

        val callback = oauth.authorize(FirstPartyClients.DESKTOP, redirect, user.username, PASSWORD, verifier)

        callback.toString() shouldStartWith redirect
        oauth
            .exchange(
                FirstPartyClients.DESKTOP,
                oauth.codeFrom(callback),
                redirect,
                verifier,
            ).refreshToken
            .shouldNotBeNull()
    }

    // An app with several networks could otherwise be handed the answer of another one (RFC 9207, D-0348).
    @Test
    fun `every answer of a sign-in names the network it comes from`() {
        val user = user(BuiltInRole.VIEWER)

        val code = oauth.authorize(FirstPartyClients.WEB, WEB_REDIRECT, user.username, PASSWORD, verifier)
        val refusal = oauth.authorize(FirstPartyClients.WEB, WEB_REDIRECT, "nobody", PASSWORD, verifier = null)

        OAuthHttp.query(code).keys shouldContainExactlyInAnyOrder listOf("code", "state", "iss")
        OAuthHttp.query(refusal).keys shouldContainAll listOf("error", "error_description", "state", "iss")
        listOf(code, refusal).map { OAuthHttp.query(it)["iss"] }.toSet() shouldBe setOf(TEST_ISSUER)
    }

    @Test
    fun `apps must use PKCE`() {
        val callback = oauth.authorize(FirstPartyClients.WEB, WEB_REDIRECT, "nobody", PASSWORD, verifier = null)

        OAuthHttp.query(callback)["error"] shouldBe "invalid_request"
    }

    @Test
    fun `a confidential client cannot refresh without its secret`() {
        val client = machineClient(listOf("groups:read"))

        oauth.error(oauth.refresh(client.clientId, "whatever")) shouldBe "invalid_client"
    }

    @Test
    fun `machine clients get their scopes as permissions`() {
        val client = machineClient(listOf("groups:read", "servers:command"))

        val token =
            oauth.tokens(
                oauth.clientCredentials(client.clientId, SECRET, listOf("groups:read", "servers:command")),
            )

        val jwt = decoder.decode(token.accessToken)
        jwt.getClaimAsString(TokenClaims.ACTOR_CLAIM) shouldBe "client:${client.clientId}"
        jwt.getClaimAsStringList(TokenClaims.PERMISSIONS_CLAIM) shouldContainExactly
            listOf("groups:read", "servers:command")
        token.refreshToken shouldBe null
    }

    @Test
    fun `tokens of a key still published verify after rotation, others never`() {
        val keys = JWKSet.parse(oauth.get("/oauth2/jwks").body()).keys.map { it.keyID }
        keys shouldContainExactly listOf(TestSigningKeys.OLD, TestSigningKeys.CURRENT)

        val old = TestSigningKeys.accessToken(TestSigningKeys.key(TestSigningKeys.OLD), listOf("servers:read"))
        val stranger =
            TestSigningKeys.accessToken(
                SigningKeys.parse("stranger", TestSigningKeys.pem(TestSigningKeys.rsa())),
                emptyList(),
            )
        val idTokenType =
            TestSigningKeys.accessToken(
                TestSigningKeys.key(TestSigningKeys.CURRENT),
                emptyList(),
                type = JOSEObjectType.JWT,
            )
        val foreignIssuer =
            TestSigningKeys.accessToken(
                TestSigningKeys.key(TestSigningKeys.CURRENT),
                emptyList(),
                issuer = "https://elsewhere.example",
            )

        oauth.getWithToken(PROBE, old).statusCode() shouldBe OK
        oauth.getWithToken(PROBE, stranger).statusCode() shouldBe UNAUTHORIZED
        oauth.getWithToken(PROBE, idTokenType).statusCode() shouldBe UNAUTHORIZED
        oauth.getWithToken(PROBE, foreignIssuer).statusCode() shouldBe UNAUTHORIZED
        oauth.get(PROBE).statusCode() shouldBe UNAUTHORIZED
    }

    @Test
    fun `an ID token is no access token`() {
        val tokens = login(user(BuiltInRole.ADMIN))

        oauth.getWithToken(PROBE, tokens.idToken ?: error("no ID token")).statusCode() shouldBe UNAUTHORIZED
        oauth.getWithToken(PROBE, tokens.accessToken).statusCode() shouldBe OK
    }

    @Test
    fun `Grafana signs in with its secret and finds its role in the ID token`() {
        val user = user(BuiltInRole.ADMIN)
        val callback =
            oauth.authorize(
                FirstPartyClients.GRAFANA,
                TEST_GRAFANA_REDIRECT,
                user.username,
                PASSWORD,
                verifier,
                scope = "openid profile email",
            )
        val code = oauth.codeFrom(callback)

        val tokens =
            oauth.exchange(
                FirstPartyClients.GRAFANA,
                code,
                TEST_GRAFANA_REDIRECT,
                verifier,
                TEST_GRAFANA_SECRET,
            )

        val claims = payload(tokens.idToken ?: error("no ID token"))
        claims[TokenClaims.GRAFANA_ROLE_CLAIM] shouldBe GrafanaRole.VIEWER
        claims[TokenClaims.USERNAME_CLAIM] shouldBe user.username
        claims[TokenClaims.EMAIL_CLAIM] shouldBe user.email
    }

    // Grafana may forward its users' tokens to data sources, so they must open nothing (D-0185).
    @Test
    fun `Grafana's access token carries no permissions, opens no API and cannot be refreshed`() {
        val user = user(BuiltInRole.ADMIN)
        val callback =
            oauth.authorize(FirstPartyClients.GRAFANA, TEST_GRAFANA_REDIRECT, user.username, PASSWORD, verifier)

        val tokens =
            oauth.exchange(
                FirstPartyClients.GRAFANA,
                oauth.codeFrom(callback),
                TEST_GRAFANA_REDIRECT,
                verifier,
                TEST_GRAFANA_SECRET,
            )

        (payload(tokens.accessToken)[TokenClaims.PERMISSIONS_CLAIM] as List<*>).isEmpty() shouldBe true
        tokens.refreshToken shouldBe null
        oauth.getWithToken(PROBE, tokens.accessToken).statusCode() shouldBe UNAUTHORIZED
    }

    @Test
    fun `the API takes a user's token only when it was issued to one of its apps`() {
        val key = TestSigningKeys.key(TestSigningKeys.CURRENT)
        val actor = "user:${UUID.randomUUID()}"

        val forDashboard =
            TestSigningKeys.accessToken(key, emptyList(), actor = actor, audience = FirstPartyClients.WEB)
        val forGrafana =
            TestSigningKeys.accessToken(key, emptyList(), actor = actor, audience = FirstPartyClients.GRAFANA)

        oauth.getWithToken(PROBE, forDashboard).statusCode() shouldBe OK
        oauth.getWithToken(PROBE, forGrafana).statusCode() shouldBe UNAUTHORIZED
    }

    @Test
    fun `Grafana's code is worthless without its secret`() {
        val user = user(BuiltInRole.VIEWER)
        val callback =
            oauth.authorize(FirstPartyClients.GRAFANA, TEST_GRAFANA_REDIRECT, user.username, PASSWORD, verifier)

        val response =
            oauth.exchangeResponse(
                FirstPartyClients.GRAFANA,
                oauth.codeFrom(callback),
                TEST_GRAFANA_REDIRECT,
                verifier,
            )

        response.statusCode() shouldBe UNAUTHORIZED
    }

    @Test
    fun `the apps' ID tokens name the user, but no email without its scope and nothing they may do`() {
        val user = user(BuiltInRole.VIEWER)
        val claims = payload(login(user).idToken ?: error("no ID token"))

        claims["sub"] shouldBe user.id.toString()
        claims.containsKey(TokenClaims.EMAIL_CLAIM) shouldBe false
        claims.containsKey(TokenClaims.PERMISSIONS_CLAIM) shouldBe false
    }

    @Test
    fun `discovery names the public origin and the routed endpoints`() {
        val discovery = oauth.get("/.well-known/openid-configuration").body()

        discovery.contains("\"issuer\":\"$TEST_ISSUER\"") shouldBe true
        discovery.contains("\"userinfo_endpoint\":\"$TEST_ISSUER/oauth2/userinfo\"") shouldBe true
        discovery.contains("\"end_session_endpoint\":\"$TEST_ISSUER/oauth2/logout\"") shouldBe true
    }

    // Each checked a client's secret for anybody who asked, and no client of OgCloud's uses them.
    @Test
    fun `the endpoints nobody uses are off`() {
        val off = listOf("/oauth2/introspect", "/oauth2/par", "/oauth2/device_authorization")

        off.associateWith { oauth.clientCredentials("nobody", "secret", emptyList(), it).statusCode() } shouldBe
            off.associateWith { NOT_FOUND }
        listOf("/.well-known/openid-configuration", "/.well-known/oauth-authorization-server").forEach { path ->
            val discovery = oauth.get(path)
            discovery.statusCode() shouldBe OK
            discovery.body().contains("\"authorization_response_iss_parameter_supported\":true") shouldBe true
            off.filter { discovery.body().contains(it) } shouldBe emptyList()
        }
    }

    private fun login(user: WebUser): OAuthHttp.Tokens {
        val callback = oauth.authorize(FirstPartyClients.WEB, WEB_REDIRECT, user.username, PASSWORD, verifier)
        OAuthHttp.query(callback)["state"] shouldBe OAuthHttp.STATE
        return oauth.exchange(FirstPartyClients.WEB, oauth.codeFrom(callback), WEB_REDIRECT, verifier)
    }

    private fun refreshOf(tokens: OAuthHttp.Tokens) = tokens.refreshToken ?: error("no refresh token")

    /** A JWT's claims, unverified: the server issued the token just now. */
    private fun payload(jwt: String): Map<String, Any?> = SignedJWT.parse(jwt).jwtClaimsSet.claims

    private fun user(role: BuiltInRole): WebUser = testUsers.create(role.id)

    private fun machineClient(scopes: List<String>): RegisteredClient {
        val id = "machine-${UUID.randomUUID().toString().take(SUFFIX)}"
        return RegisteredClient
            .withId(id)
            .clientId(id)
            .clientSecret(passwords.hash(SECRET))
            .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
            .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
            .scopes { it.addAll(scopes) }
            .build()
            .also(clients::save)
    }

    private companion object {
        const val PASSWORD = TestUsers.PASSWORD
        const val SECRET = "machine-secret"
        const val WEB_REDIRECT = "$TEST_ISSUER/auth/callback"
        const val PROBE = "/api/v1/probes/client"
        const val SUFFIX = 8
        const val OK = 200
        const val BAD_REQUEST = 400
        const val NOT_FOUND = 404
        const val PARALLEL_ROUNDS = 5
        const val UNAUTHORIZED = 401
    }
}
