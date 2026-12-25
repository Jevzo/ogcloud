package io.ogwars.cloud.api.auth

import io.ogwars.cloud.domain.common.sha256Hex
import io.ogwars.cloud.domain.store.RotatedToken
import io.ogwars.cloud.domain.store.RotatedTokenStore
import io.kotest.matchers.maps.shouldContainKey
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.ClientAuthenticationMethod
import org.springframework.security.oauth2.core.OAuth2RefreshToken
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient
import org.springframework.transaction.support.TransactionOperations
import java.time.Duration
import java.time.Instant
import java.time.InstantSource
import java.time.ZoneOffset

class RefreshTokenRotationTest {
    private var now = Instant.parse("2026-10-27T12:00:00Z")
    private val remembered = mutableMapOf<String, Pair<RotatedToken, Duration>>()
    private val rotated =
        object : RotatedTokenStore {
            override fun remember(
                tokenHash: String,
                token: RotatedToken,
                ttl: Duration,
            ) {
                remembered[tokenHash] = token to ttl
            }

            override fun find(tokenHash: String): RotatedToken? = remembered[tokenHash]?.first
        }
    private val delegate = InMemoryOAuth2AuthorizationService()
    private val service =
        RefreshTokenRotation(
            delegate,
            rotated,
            InstantSource { now }.withZone(ZoneOffset.UTC),
            TransactionOperations.withoutTransaction(),
        ) { delegate.findById(it) != null }
    private val first = authorization(refresh("first", expiresIn = Duration.ofDays(30)))

    @Test
    fun `a rotation remembers the old token until it would have expired`() {
        service.save(first)

        service.save(rotate(first, "second"))

        remembered shouldContainKey sha256Hex("first")
        remembered.getValue(sha256Hex("first")) shouldBe (RotatedToken(first.id, now) to Duration.ofDays(30))
        service.findByToken("second", OAuth2TokenType.REFRESH_TOKEN).shouldNotBeNull()
    }

    // The answer to a refresh never arrives when the page is left, so the browser still holds the old token (D-0312).
    @Test
    fun `a token rotated within the last 30 seconds goes on with its authorization`() {
        service.save(first)
        service.save(rotate(first, "second"))
        now = now.plusSeconds(30)

        val again = service.findByToken("first", OAuth2TokenType.REFRESH_TOKEN).shouldNotBeNull()

        again.refreshToken?.token?.tokenValue shouldBe "second"
        service.save(rotate(again, "third"))
        now = now.plusSeconds(1)
        service.findByToken("second", OAuth2TokenType.REFRESH_TOKEN).shouldNotBeNull()
        service.findByToken("first", OAuth2TokenType.REFRESH_TOKEN) shouldBe null
        delegate.findById(first.id) shouldBe null
    }

    // Signing out names no token type; whoever does it with the old token wants the login gone.
    @Test
    fun `revoking a token rotated a moment ago ends the authorization`() {
        service.save(first)
        service.save(rotate(first, "second"))

        service.findByToken("first", null) shouldBe null

        delegate.findById(first.id) shouldBe null
    }

    @Test
    fun `presenting a rotated token later revokes the authorization`() {
        service.save(first)
        service.save(rotate(first, "second"))
        now = now.plusSeconds(31)

        service.findByToken("first", OAuth2TokenType.REFRESH_TOKEN) shouldBe null

        delegate.findById(first.id) shouldBe null
        service.findByToken("second", OAuth2TokenType.REFRESH_TOKEN) shouldBe null
    }

    @Test
    fun `saving without a new refresh token remembers nothing`() {
        service.save(first)

        service.save(OAuth2Authorization.from(first).attribute("touched", true).build())

        remembered shouldBe emptyMap()
    }

    @Test
    fun `unknown tokens of other types never revoke anything`() {
        service.save(first)
        service.save(rotate(first, "second"))

        service.findByToken("first", OAuth2TokenType.ACCESS_TOKEN) shouldBe null

        delegate.findById(first.id).shouldNotBeNull()
    }

    private fun rotate(
        authorization: OAuth2Authorization,
        value: String,
    ) = OAuth2Authorization.from(authorization).refreshToken(refresh(value, Duration.ofDays(30))).build()

    private fun refresh(
        value: String,
        expiresIn: Duration,
    ) = OAuth2RefreshToken(value, now, now.plus(expiresIn))

    private fun authorization(refresh: OAuth2RefreshToken) =
        OAuth2Authorization
            .withRegisteredClient(CLIENT)
            .id("authorization-1")
            .principalName("someone")
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .refreshToken(refresh)
            .build()

    private companion object {
        val CLIENT: RegisteredClient =
            RegisteredClient
                .withId("app")
                .clientId("app")
                .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("http://127.0.0.1/callback")
                .build()
    }
}
