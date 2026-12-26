package io.ogwars.cloud.api.auth

import io.ogwars.cloud.domain.common.sha256Hex
import org.springframework.security.oauth2.core.OAuth2AccessToken
import org.springframework.security.oauth2.core.OAuth2RefreshToken
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType

/**
 * Stores access and refresh tokens as hashes, so a copy of the database or its backup signs nobody in (D-0329). Only
 * the token an authorization was found by is there in the clear, since Spring looks for it once more.
 */
class HashedTokens(
    private val delegate: OAuth2AuthorizationService,
) : OAuth2AuthorizationService by delegate {
    override fun save(authorization: OAuth2Authorization) =
        delegate.save(authorization.withTokens { PREFIX + hashOf(it) })

    /** A request that names no type revokes an access or refresh token, never a code. */
    override fun findByToken(
        token: String,
        tokenType: OAuth2TokenType?,
    ): OAuth2Authorization? {
        if (tokenType != null && tokenType !in HASHED) return delegate.findByToken(token, tokenType)
        val stored = PREFIX + sha256Hex(token)
        return delegate.findByToken(stored, tokenType)?.withTokens { if (it == stored) token else it }
    }

    private fun OAuth2Authorization.withTokens(change: (String) -> String): OAuth2Authorization {
        val changed = OAuth2Authorization.from(this)
        accessToken?.token?.let {
            changed.accessToken(
                OAuth2AccessToken(it.tokenType, change(it.tokenValue), it.issuedAt, it.expiresAt, it.scopes),
            )
        }
        refreshToken?.token?.let {
            changed.refreshToken(OAuth2RefreshToken(change(it.tokenValue), it.issuedAt, it.expiresAt))
        }
        return changed.build()
    }

    companion object {
        /** No token begins with it, and V9 writes it too. */
        private const val PREFIX = "sha256:"
        private val HASHED = setOf(OAuth2TokenType.ACCESS_TOKEN, OAuth2TokenType.REFRESH_TOKEN)

        /** The hash of an authorization's token, whether the authorization holds the token or already its hash. */
        fun hashOf(value: String): String =
            if (value.startsWith(PREFIX)) value.removePrefix(PREFIX) else sha256Hex(value)
    }
}
