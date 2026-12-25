package io.ogwars.cloud.api.auth

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.security.core.Authentication
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService
import org.springframework.security.web.authentication.WebAuthenticationDetails
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.Session
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.security.Principal
import java.time.Instant
import java.util.UUID

/** An app holding tokens for a user: one sign-in on one device, or one still in progress (no tokens yet). */
data class ActiveLogin(
    val id: String,
    val clientId: String,
    val grantType: String,
    val signedInAt: Instant?,
    /** When its tokens were last issued, which a refresh renews. */
    val lastActiveAt: Instant?,
    val expiresAt: Instant?,
    /** Where it was signed in from; only [Logins.stored] reads it. */
    val address: String? = null,
)

/** A finished sign-in, which has its tokens and so all its times. */
data class SignedInLogin(
    val id: String,
    val clientId: String,
    val signedInAt: Instant,
    val lastActiveAt: Instant,
    val expiresAt: Instant,
) {
    companion object {
        fun of(login: ActiveLogin): SignedInLogin {
            fun Instant?.known(name: String) = requireNotNull(this) { "Login ${login.id} holds tokens but no $name" }
            return SignedInLogin(
                login.id,
                login.clientId,
                login.signedInAt.known("sign-in time"),
                login.lastActiveAt.known("token issue time"),
                login.expiresAt.known("expiry"),
            )
        }
    }
}

/** Authorizations by user or client, plus a user's login sessions via the index; revoking a user ends both (D-0094, D-0095). */
@Component
class Logins(
    private val jdbc: JdbcClient,
    private val sessions: FindByIndexNameSessionRepository<out Session>,
    private val authorizations: OAuth2AuthorizationService,
) {
    fun revokeUser(userId: UUID) {
        // Users sign in with their id as the principal name (WebUserDetails).
        val principal = userId.toString()
        jdbc
            .sql(
                "delete from oauth2_authorization where principal_name = :principal",
            ).param("principal", principal)
            .update()
        sessions.findByPrincipalName(principal).keys.forEach(sessions::deleteById)
    }

    /** Every authorization stored for the user, sign-ins still in progress included (D-0107). */
    fun stored(userId: UUID): List<ActiveLogin> =
        query(userId, completedOnly = false).map { it.copy(address = addressOf(it.id)) }

    /** Spring keeps who signed in, and from where, with the login. */
    private fun addressOf(id: String): String? {
        val login = authorizations.findById(id)?.getAttribute<Any>(Principal::class.java.name) as? Authentication
        return (login?.details as? WebAuthenticationDetails)?.remoteAddress
    }

    /** The user's finished sign-ins, newest activity first (D-0213). */
    fun signedIn(userId: UUID): List<SignedInLogin> = query(userId, completedOnly = true).map(SignedInLogin::of)

    /**
     * Ends one of the user's logins. The user's login sessions end too: one of them could sign that device in again
     * without credentials, and they are only needed while signing in.
     */
    fun revoke(
        userId: UUID,
        id: String,
    ): Boolean {
        val principal = userId.toString()
        val removed =
            jdbc
                .sql("delete from oauth2_authorization where id = :id and principal_name = :principal")
                .param("id", id)
                .param("principal", principal)
                .update() > 0
        if (removed) sessions.findByPrincipalName(principal).keys.forEach(sessions::deleteById)
        return removed
    }

    private fun query(
        userId: UUID,
        completedOnly: Boolean,
    ): List<ActiveLogin> =
        jdbc
            .sql(
                """
                select a.id, c.client_id, a.authorization_grant_type,
                    coalesce(a.authorization_code_issued_at, a.access_token_issued_at) as signed_in_at,
                    coalesce(a.refresh_token_issued_at, a.access_token_issued_at) as last_active_at,
                    coalesce(a.refresh_token_expires_at, a.access_token_expires_at) as expires_at
                from oauth2_authorization a join oauth2_registered_client c on c.id = a.registered_client_id
                where a.principal_name = :principal and (:all or a.access_token_value is not null)
                order by last_active_at desc nulls last
                """.trimIndent(),
            ).param("principal", userId.toString())
            .param("all", !completedOnly)
            .query { rs, _ ->
                ActiveLogin(
                    rs.getString("id"),
                    rs.getString("client_id"),
                    rs.getString("authorization_grant_type"),
                    rs.getTimestamp("signed_in_at")?.toInstant(),
                    rs.getTimestamp("last_active_at")?.toInstant(),
                    rs.getTimestamp("expires_at")?.toInstant(),
                )
            }.list()

    /** Deletes a client with its logins and consents. */
    @Transactional
    fun removeClient(registeredClientId: String) {
        revokeClient(registeredClientId)
        jdbc
            .sql("delete from oauth2_authorization_consent where registered_client_id = :id")
            .param("id", registeredClientId)
            .update()
        jdbc.sql("delete from oauth2_registered_client where id = :id").param("id", registeredClientId).update()
    }

    fun revokeClient(registeredClientId: String) {
        jdbc
            .sql(
                "delete from oauth2_authorization where registered_client_id = :id",
            ).param("id", registeredClientId)
            .update()
    }
}
