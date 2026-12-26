package io.ogwars.cloud.api.auth.mfa

import io.ogwars.cloud.api.auth.AuthProperties
import io.ogwars.cloud.api.auth.SealedSecret
import io.ogwars.cloud.api.auth.SecretCipher
import io.ogwars.cloud.api.auth.SignInAccount
import io.ogwars.cloud.api.auth.SignInGuard
import io.ogwars.cloud.api.auth.SignInSecret
import io.ogwars.cloud.domain.common.REDACTED
import io.ogwars.cloud.domain.common.sha256Hex
import io.ogwars.cloud.domain.store.ConflictException
import io.ogwars.cloud.domain.store.StoredTotp
import io.ogwars.cloud.domain.store.TotpStore
import io.ogwars.cloud.domain.user.Base32
import io.ogwars.cloud.domain.user.Totp
import io.ogwars.cloud.domain.user.WebUser
import io.ogwars.cloud.service.SecretGenerator
import com.fasterxml.jackson.annotation.JsonIgnore
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.net.URLEncoder
import java.security.GeneralSecurityException
import java.time.Clock
import java.util.Base64
import java.util.UUID

/** What an authenticator app needs: the secret, and the same as an `otpauth://` link. */
data class TotpEnrollment(
    val secret: String,
    val uri: String,
) {
    /** Tells one enrollment from another without giving its secret away. */
    @get:JsonIgnore
    val fingerprint: String get() = sha256Hex(secret)

    // The link carries the secret too.
    override fun toString() = "TotpEnrollment(secret=$REDACTED, uri=$REDACTED)"
}

/** Authenticator-app codes (D-0084), with secrets encrypted at rest (D-0097). */
@Service
class TotpService(
    private val totps: TotpStore,
    private val guard: FactorGuard,
    private val signIns: SignInGuard,
    private val cipher: SecretCipher,
    private val secrets: SecretGenerator,
    private val properties: AuthProperties,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val totp = Totp()

    fun isEnrolled(userId: UUID): Boolean = totps.find(userId)?.confirmedAt != null

    /**
     * The enrollment this login [started], so a mistyped first code does not change the secret. Another login's is
     * replaced: whoever saw its secret would have the owner's codes from then on.
     */
    fun resumeOrStart(
        user: WebUser,
        started: String?,
    ): TotpEnrollment {
        val pending = totps.find(user.id)?.takeIf { it.confirmedAt == null }
        val resumed = pending?.let { enrollment(user.username, open(it)) }?.takeIf { it.fingerprint == started }
        return resumed ?: startEnrollment(user)
    }

    fun startEnrollment(user: WebUser): TotpEnrollment {
        val secret = Base64.getUrlDecoder().decode(secrets.next())
        val sealed = cipher.seal(secret, context(user.id))
        if (!totps.startEnrollment(StoredTotp(user.id, sealed.keyId, sealed.bytes))) {
            throw ConflictException("Remove the current authenticator before adding another")
        }
        return enrollment(user.username, secret)
    }

    /** Confirms the pending authenticator with its first code; false for a wrong code, a conflict if none is pending. */
    fun confirm(
        userId: UUID,
        code: String,
    ): Boolean {
        val pending =
            totps.find(userId)?.takeIf { it.confirmedAt == null }
                ?: throw ConflictException("No authenticator is waiting for its first code")
        val now = clock.instant()
        val step = totp.verify(open(pending), code, now, lastUsedStep = null) ?: return false
        if (!totps.confirm(userId, now, step)) throw ConflictException("The authenticator was confirmed meanwhile")
        return true
    }

    /** True once per valid code: a code used before is refused. Wrong ones count against the account (D-0293). */
    fun verify(
        userId: UUID,
        code: String,
    ): Boolean {
        val enrolled = totps.find(userId)?.takeIf { it.confirmedAt != null } ?: return false
        return signIns.check(SignInAccount.of(userId), SignInSecret.CODE) {
            val step = totp.verify(open(enrolled), code, clock.instant(), enrolled.lastUsedStep)
            step != null && totps.markUsed(userId, step)
        }
    }

    /** Needs a current code (D-0108); an owner keeps it unless a passkey stands in (D-0097). */
    fun remove(
        user: WebUser,
        code: String,
    ) = guard.remove(user) {
        require(verify(user.id, code)) { "Wrong code" }
        totps.delete(user.id)
    }

    /** Keys that stored authenticators need and the API does not have. */
    fun missingKeys(): Set<String> = totps.keyIds() - cipher.keyIds

    /** Stores every authenticator under the active key, but for unreadable ones; returns how many moved. */
    fun resealUnderActiveKey(): Int = totps.notUnder(cipher.activeKeyId).count(::reseal)

    private fun reseal(stored: StoredTotp): Boolean =
        try {
            val sealed = cipher.seal(open(stored), context(stored.userId))
            totps.reseal(stored, sealed.keyId, sealed.bytes)
        } catch (e: GeneralSecurityException) {
            log.error("The authenticator of user {} does not open under key {}", stored.userId, stored.keyId, e)
            false
        }

    private fun enrollment(
        username: String,
        secret: ByteArray,
    ): TotpEnrollment {
        val encoded = Base32.encode(secret)
        return TotpEnrollment(encoded, uri(username, encoded))
    }

    private fun open(stored: StoredTotp) =
        cipher.open(SealedSecret(stored.keyId, stored.encryptedSecret), context(stored.userId))

    private fun context(userId: UUID) = userId.toString().toByteArray()

    private fun uri(
        username: String,
        secret: String,
    ): String {
        val issuer = properties.issuer.host
        val label = URLEncoder.encode("$issuer:$username", Charsets.UTF_8).replace("+", "%20")
        val query =
            "secret=$secret&issuer=${URLEncoder.encode(issuer, Charsets.UTF_8)}&algorithm=SHA1&digits=${Totp.DIGITS}" +
                "&period=${Totp.STEP_SECONDS}"
        return "otpauth://totp/$label?$query"
    }
}
