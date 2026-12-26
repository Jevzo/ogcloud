package io.ogwars.cloud.api.auth.mfa

import io.ogwars.cloud.domain.common.OutageDetector
import io.ogwars.cloud.domain.common.isOutage
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.domain.user.AccountNames
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.security.authentication.DisabledException
import org.springframework.security.core.AuthenticationException
import org.springframework.security.web.authentication.AuthenticationFailureHandler
import org.springframework.security.web.webauthn.api.CredentialRecord
import org.springframework.security.web.webauthn.api.ImmutableCredentialRecord
import org.springframework.security.web.webauthn.api.PublicKeyCredentialUserEntity
import org.springframework.security.web.webauthn.management.PublicKeyCredentialUserEntityRepository
import org.springframework.security.web.webauthn.management.RelyingPartyAuthenticationRequest
import org.springframework.security.web.webauthn.management.UserCredentialRepository
import org.springframework.security.web.webauthn.management.WebAuthnRelyingPartyOperations
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID

/** A passkey's name as the user gave it at registration or rename. */
fun passkeyLabel(raw: String): String = AccountNames.name("A passkey", raw)

/**
 * Spring's credential store, which checks a new passkey's name as a rename does and reports it as [added]. Sign-ins save
 * existing passkeys too; those pass unchecked, so a name stored before the rule never blocks a sign-in.
 */
class LabelledCredentials(
    private val delegate: UserCredentialRepository,
    private val added: (CredentialRecord) -> Unit,
) : UserCredentialRepository by delegate {
    override fun save(record: CredentialRecord) {
        if (delegate.findByCredentialId(record.credentialId) != null) return delegate.save(record)
        val named = ImmutableCredentialRecord.fromCredentialRecord(record).label(passkeyLabel(record.label)).build()
        delegate.save(named)
        added(named)
    }
}

/** Refuses the passkeys of disabled and deleted users, which Spring does for passwords only. */
class EnabledUsersPasskeys(
    private val delegate: WebAuthnRelyingPartyOperations,
    private val users: WebUserStore,
) : WebAuthnRelyingPartyOperations by delegate {
    override fun authenticate(request: RelyingPartyAuthenticationRequest): PublicKeyCredentialUserEntity {
        val entity = delegate.authenticate(request)
        if (users.find(UUID.fromString(entity.name))?.value?.enabled != true) {
            throw DisabledException("The user is disabled")
        }
        return entity
    }
}

/**
 * Answers a refused passkey with 401. Spring takes whatever goes wrong while it checks one for a wrong passkey, an
 * unreachable database too, which has to be answered as such instead (D-0330).
 */
class PasskeyRefusal(
    private val dependencies: List<OutageDetector>,
) : AuthenticationFailureHandler {
    override fun onAuthenticationFailure(
        request: HttpServletRequest,
        response: HttpServletResponse,
        failure: AuthenticationException,
    ) {
        if (dependencies.isOutage(failure)) throw failure
        response.status = HttpStatus.UNAUTHORIZED.value()
    }
}

/** A passkey as the API shows it; the id is its credential id in base64url. */
data class PasskeyView(
    val id: String,
    val label: String,
    val createdAt: Instant,
    val lastUsedAt: Instant,
) {
    companion object {
        fun of(record: CredentialRecord) =
            PasskeyView(record.credentialId.toBase64UrlString(), record.label, record.created, record.lastUsed)
    }
}

/** A user's registered passkeys (D-0085), stored by Spring under the principal name, which is the user's id. */
@Component
class Passkeys(
    private val userEntities: PublicKeyCredentialUserEntityRepository,
    private val credentials: UserCredentialRepository,
) {
    fun exist(userId: UUID): Boolean =
        userEntities.findByUsername(userId.toString())?.let { credentials.findByUserId(it.id).isNotEmpty() } == true

    fun list(userId: UUID): List<CredentialRecord> =
        userEntities.findByUsername(userId.toString())?.let { credentials.findByUserId(it.id) }.orEmpty()

    /** One of the user's passkeys by its credential id, as the API shows it (base64url). */
    fun find(
        userId: UUID,
        id: String,
    ): CredentialRecord =
        list(userId).find { it.credentialId.toBase64UrlString() == id }
            ?: throw NoSuchElementException("No such passkey")

    fun rename(
        record: CredentialRecord,
        label: String,
    ) = credentials.save(ImmutableCredentialRecord.fromCredentialRecord(record).label(label).build())

    fun remove(record: CredentialRecord) = credentials.delete(record.credentialId)

    /** Credentials go with their user entity (V2 cascades). */
    fun deleteAll(userId: UUID) {
        userEntities.findByUsername(userId.toString())?.let { userEntities.delete(it.id) }
    }
}
