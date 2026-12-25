package io.ogwars.cloud.api.auth

import io.ogwars.cloud.domain.common.sha256Hex
import io.ogwars.cloud.domain.store.RotatedToken
import io.ogwars.cloud.domain.store.RotatedTokenStore
import org.slf4j.LoggerFactory
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2ErrorCodes
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType
import org.springframework.transaction.support.TransactionOperations
import java.time.Clock
import java.time.Duration

/**
 * Remembers every refresh token rotated away. Presenting one again means the client or a thief kept a copy,
 * so the whole authorization is revoked (D-0090), unless it was rotated a moment ago: then the answer may never have
 * reached the client, say because its page was left, and the login goes on (D-0312).
 */
class RefreshTokenRotation(
    private val delegate: OAuth2AuthorizationService,
    private val rotated: RotatedTokenStore,
    private val clock: Clock,
    private val transactions: TransactionOperations,
    /** Whether the authorization of this id is stored; its row stays locked until the transaction ends. */
    private val locked: (String) -> Boolean,
) : OAuth2AuthorizationService by delegate {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun save(authorization: OAuth2Authorization) = transactions.executeWithoutResult { store(authorization) }

    private fun store(authorization: OAuth2Authorization) {
        // Signed out: Spring would keep the login, marked, in the list of signed-in devices until its tokens' end.
        if (authorization.isOver()) return delegate.remove(authorization)
        // Revoked while its code or refresh token was being redeemed: storing it would bring the login back.
        if (authorization.belongsToLogin() && !locked(authorization.id)) {
            throw OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_GRANT)
        }
        val previous = delegate.findById(authorization.id)?.refreshToken?.token
        val expiresAt = previous?.expiresAt
        val hash = previous?.tokenValue?.let(HashedTokens::hashOf)
        val next =
            authorization.refreshToken
                ?.token
                ?.tokenValue
                ?.let(HashedTokens::hashOf)
        if (hash != null && expiresAt != null && hash != next) {
            val now = clock.instant()
            val remaining = Duration.between(now, expiresAt)
            if (remaining.isPositive) {
                rotated.remember(hash, RotatedToken(authorization.id, now), remaining)
            }
        }
        delegate.save(authorization)
    }

    override fun findByToken(
        token: String,
        tokenType: OAuth2TokenType?,
    ): OAuth2Authorization? =
        delegate.findByToken(token, tokenType)
            ?: when (tokenType) {
                OAuth2TokenType.REFRESH_TOKEN -> rotatedAway(token, GRACE)

                // A revocation names no type and ends the login, whichever of its tokens it brings.
                null -> rotatedAway(token, grace = Duration.ZERO)

                else -> null
            }

    /** A sign-in is stored first with its code alone, so one that has an access token was stored before. */
    private fun OAuth2Authorization.belongsToLogin() =
        authorizationGrantType == AuthorizationGrantType.AUTHORIZATION_CODE && accessToken != null

    /** Its last means of getting a token was revoked, by its app or because its code was presented twice. */
    private fun OAuth2Authorization.isOver() = (refreshToken ?: accessToken)?.isInvalidated == true

    private fun rotatedAway(
        token: String,
        grace: Duration,
    ): OAuth2Authorization? {
        val known = rotated.find(sha256Hex(token)) ?: return null
        val reused = delegate.findById(known.authorizationId) ?: return null
        if (grace.isPositive && Duration.between(known.rotatedAt, clock.instant()) <= grace) return reused
        log.warn(
            "A rotated refresh token was presented again; revoking authorization {} of {}",
            reused.id,
            reused.registeredClientId,
        )
        delegate.remove(reused)
        return null
    }

    private companion object {
        val GRACE: Duration = Duration.ofSeconds(30)
    }
}
