package io.ogwars.cloud.api.auth.clients

import io.ogwars.cloud.api.auth.AuthProperties
import io.ogwars.cloud.api.auth.FirstPartyClients
import io.ogwars.cloud.api.auth.Logins
import io.ogwars.cloud.api.auth.Owners
import io.ogwars.cloud.api.auth.hash
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.common.IdGenerator
import io.ogwars.cloud.domain.common.REDACTED
import io.ogwars.cloud.domain.store.ConflictException
import io.ogwars.cloud.domain.store.StaleUpdateException
import io.ogwars.cloud.domain.user.AccountNames
import io.ogwars.cloud.domain.user.ApiPermission
import io.ogwars.cloud.service.SecretGenerator
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.ClientAuthenticationMethod
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.util.StringUtils
import java.time.Instant

data class OAuthClientView(
    val clientId: String,
    val name: String,
    val scopes: List<String>,
    /** The dashboard, desktop and mobile apps and Grafana; OgCloud manages them itself. */
    val firstParty: Boolean,
    val createdAt: Instant,
    /** What an update names, so nobody's change undoes another's unseen (D-0331). */
    val version: Long,
)

/** A machine client's credentials; the secret is shown this once and stored only as a bcrypt hash. */
data class OAuthClientCredentials(
    val clientId: String,
    val clientSecret: String,
    val name: String,
    val scopes: List<String>,
) {
    override fun toString() =
        "OAuthClientCredentials(clientId=$clientId, clientSecret=$REDACTED, name=$name, scopes=$scopes)"
}

/** Machine clients with client credentials (D-0040); their scopes are permissions, set by owners only (D-0094). */
@Service
class OAuthClientManagement(
    private val clients: RegisteredClientRepository,
    private val jdbc: JdbcClient,
    private val owners: Owners,
    private val logins: Logins,
    private val passwords: PasswordEncoder,
    private val secrets: SecretGenerator,
    private val ids: IdGenerator,
    private val properties: AuthProperties,
    private val transactions: TransactionTemplate,
) {
    fun list(): List<OAuthClientView> =
        jdbc
            .sql(
                """
                select client_id, client_name, scopes, client_id_issued_at, version from oauth2_registered_client
                order by client_id_issued_at, client_id
                """.trimIndent(),
            ).query { rs, _ ->
                OAuthClientView(
                    clientId = rs.getString("client_id"),
                    name = rs.getString("client_name"),
                    scopes = StringUtils.commaDelimitedListToSet(rs.getString("scopes")).sorted(),
                    firstParty = rs.getString("client_id") in FirstPartyClients.ALL,
                    createdAt = rs.getTimestamp("client_id_issued_at").toInstant(),
                    version = rs.getLong("version"),
                )
            }.list()

    fun get(clientId: String): OAuthClientView = machine(clientId).toView(version(clientId))

    fun create(
        actor: Actor,
        name: String,
        scopes: Collection<String>,
    ): OAuthClientCredentials {
        owners.requireOwner(actor)
        val id = ids.next().toString()
        val secret = secrets.next()
        val client =
            RegisteredClient
                .withId(id)
                .clientId(id)
                .clientName(AccountNames.name("A client", name))
                .clientSecret(passwords.hash(secret))
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_POST)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .scopes { it.addAll(scopes.requirePermissions()) }
                .tokenSettings(TokenSettings.builder().accessTokenTimeToLive(properties.tokens.accessToken).build())
                .build()
        clients.save(client)
        return client.credentials(secret)
    }

    fun update(
        actor: Actor,
        clientId: String,
        expectedVersion: Long,
        name: String,
        scopes: Collection<String>,
    ): OAuthClientView {
        owners.requireOwner(actor)
        return changing(clientId) { client, version ->
            if (version != expectedVersion) {
                throw StaleUpdateException("OAuth client $clientId changed since version $expectedVersion")
            }
            val updated =
                RegisteredClient
                    .from(client)
                    .clientName(AccountNames.name("A client", name))
                    .scopes {
                        it.clear()
                        it.addAll(scopes.requirePermissions())
                    }.build()
            clients.save(updated)
            jdbc
                .sql("update oauth2_registered_client set version = version + 1 where id = :id")
                .param("id", updated.id)
                .update()
            updated.toView(version + 1)
        }
    }

    /**
     * Issues a new secret and drops the client's authorizations; access tokens already issued last until they expire.
     * Owner-only, since the secret carries the client's scopes (D-0108).
     */
    fun rotateSecret(
        actor: Actor,
        clientId: String,
    ): OAuthClientCredentials {
        owners.requireOwner(actor)
        val secret = secrets.next()
        val hash = passwords.hash(secret)
        return changing(clientId) { client, _ ->
            val rotated = RegisteredClient.from(client).clientSecret(hash).build()
            clients.save(rotated)
            logins.revokeClient(rotated.id)
            rotated.credentials(secret)
        }
    }

    fun delete(
        actor: Actor,
        clientId: String,
    ) {
        owners.requireOwner(actor)
        logins.removeClient(machine(clientId).id)
    }

    /** Runs [change] while nobody else changes the client: Spring saves one whole, its secret and scopes included. */
    private fun <T : Any> changing(
        clientId: String,
        change: (RegisteredClient, Long) -> T,
    ): T =
        checkNotNull(
            transactions.execute {
                val version = version(clientId, lock = "for update")
                change(machine(clientId), version)
            },
        )

    private fun version(
        clientId: String,
        lock: String = "",
    ): Long =
        jdbc
            .sql("select version from oauth2_registered_client where client_id = :id $lock")
            .param("id", clientId)
            .query(Long::class.java)
            .optional()
            .orElseThrow { unknown(clientId) }

    private fun unknown(clientId: String) = NoSuchElementException("OAuth client $clientId does not exist")

    private fun machine(clientId: String): RegisteredClient {
        val client =
            clients.findByClientId(clientId) ?: throw unknown(clientId)
        if (client.isFirstParty()) throw ConflictException("OgCloud manages its own apps' clients")
        return client
    }

    private fun RegisteredClient.isFirstParty() = clientId in FirstPartyClients.ALL

    private fun RegisteredClient.toView(version: Long) =
        OAuthClientView(
            clientId,
            clientName,
            scopes.sorted(),
            isFirstParty(),
            clientIdIssuedAt ?: Instant.EPOCH,
            version,
        )

    private fun RegisteredClient.credentials(secret: String) =
        OAuthClientCredentials(clientId, secret, clientName, scopes.sorted())

    private fun Collection<String>.requirePermissions(): Set<String> {
        require(isNotEmpty()) { "A client needs at least one permission" }
        return ApiPermission.parse(this).map { it.scope }.toSet()
    }
}
