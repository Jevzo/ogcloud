package io.ogwars.cloud.api.auth

import io.ogwars.cloud.api.audit.AuditTrail
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.audit.ActorType
import io.ogwars.cloud.domain.store.WebUserStore
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionOperations
import java.time.Clock
import java.util.UUID

/** Audits what happens to an account outside the API's own endpoints: sign-ins and second factors added there (D-0329). */
@Component
class AccountEvents(
    private val trail: AuditTrail,
    private val users: WebUserStore,
    private val clock: Clock,
) {
    /** Also what the Users page shows as the last sign-in. */
    fun signedIn(
        userId: UUID,
        clientId: String,
    ) {
        users.recordSignIn(userId, clock.instant())
        record(userId, "account.signed-in", mapOf("clientId" to clientId))
    }

    fun authenticatorAdded(userId: UUID) = record(userId, "account.authenticator-added")

    fun passkeyAdded(
        userId: UUID,
        passkeyId: String,
    ) = record(userId, "account.passkey-added", mapOf("passkeyId" to passkeyId))

    private fun record(
        userId: UUID,
        action: String,
        details: Map<String, String> = emptyMap(),
    ) = trail.record(Actor(ActorType.USER, userId.toString()), action, TARGET_TYPE, userId.toString(), details)

    companion object {
        const val TARGET_TYPE = "users"
    }
}

/** Notices sign-ins: a person's login counts once an app has redeemed its code, and its refreshes do not. */
class NoticedSignIns(
    private val delegate: OAuth2AuthorizationService,
    private val transactions: TransactionOperations,
    private val signedIn: (OAuth2Authorization) -> Unit,
) : OAuth2AuthorizationService by delegate {
    override fun save(authorization: OAuth2Authorization) {
        val redeems =
            authorization.authorizationGrantType == AuthorizationGrantType.AUTHORIZATION_CODE &&
                authorization.accessToken != null &&
                delegate.findById(authorization.id)?.accessToken == null
        if (!redeems) return delegate.save(authorization)
        // Both or neither: a sign-in that cannot be noted leaves no login that nobody got the tokens of. Noted first, since
        // a change of the account locks the account before its logins too.
        transactions.executeWithoutResult {
            signedIn(authorization)
            delegate.save(authorization)
        }
    }
}
