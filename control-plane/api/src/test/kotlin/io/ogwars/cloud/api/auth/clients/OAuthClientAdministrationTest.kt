package io.ogwars.cloud.api.auth.clients

import io.ogwars.cloud.api.auth.FirstPartyClients
import io.ogwars.cloud.apitest.ApiTest
import io.ogwars.cloud.apitest.OAuthHttp
import io.ogwars.cloud.apitest.TestUsers
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.audit.ActorType
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.domain.user.ApiPermission
import io.ogwars.cloud.domain.user.BuiltInRole
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.transaction.support.TransactionTemplate
import java.net.http.HttpResponse
import java.util.concurrent.CompletableFuture
import kotlin.time.Duration.Companion.seconds

@ApiTest
class OAuthClientAdministrationTest(
    @LocalServerPort port: Int,
    @Autowired users: WebUserStore,
    @Autowired passwords: PasswordEncoder,
    @Autowired private val management: OAuthClientManagement,
    @Autowired private val transactions: TransactionTemplate,
    @Autowired private val jdbc: JdbcClient,
) {
    private val oauth = OAuthHttp(port)
    private val testUsers = TestUsers(users, passwords)
    private val owner = testUsers.create(BuiltInRole.OWNER.id)
    private val ownerToken = testUsers.token(owner)

    @Test
    fun `owners create machine clients whose secret works once shown`() {
        val created = oauth.json(oauth.call("POST", CLIENTS, ownerToken, client(listOf("groups:read", "servers:read"))))
        val clientId = created["clientId"] as String

        oauth
            .clientCredentials(
                clientId,
                created["clientSecret"] as String,
                listOf("groups:read"),
            ).statusCode() shouldBe
            OK
        val listed = oauth.jsonList(oauth.call("GET", CLIENTS, ownerToken)).map { it as Map<*, *> }
        listed.single { it["clientId"] == clientId }["scopes"] shouldBe listOf("groups:read", "servers:read")
        listed.single { it["clientId"] == FirstPartyClients.WEB }["firstParty"] shouldBe true
    }

    @Test
    fun `scopes and secrets are managed by owners only`() {
        val manager = testUsers.create(BuiltInRole.ADMIN.id)
        val managerToken = testUsers.token(manager, listOf(ApiPermission.OAUTH_CLIENTS_WRITE))

        oauth.call("POST", CLIENTS, managerToken, client(listOf("groups:read"))).statusCode() shouldBe FORBIDDEN
        val clientId = oauth.json(oauth.call("POST", CLIENTS, ownerToken, client(listOf("groups:read"))))["clientId"]
        val change = client(listOf("groups:read")) + ("version" to 0)
        oauth.call("PUT", "$CLIENTS/$clientId", managerToken, change).statusCode() shouldBe FORBIDDEN
        oauth.call("POST", "$CLIENTS/$clientId/secret", managerToken).statusCode() shouldBe FORBIDDEN
        oauth.call("DELETE", "$CLIENTS/$clientId", managerToken).statusCode() shouldBe FORBIDDEN
        oauth.call("POST", CLIENTS, ownerToken, client(listOf("not-a-permission"))).statusCode() shouldBe BAD_REQUEST
        oauth.call("POST", CLIENTS, ownerToken, client(emptyList())).statusCode() shouldBe BAD_REQUEST
    }

    @Test
    fun `a rotated secret replaces the old one`() {
        val created = oauth.json(oauth.call("POST", CLIENTS, ownerToken, client(listOf("groups:read"))))
        val clientId = created["clientId"] as String

        val rotated = oauth.json(oauth.call("POST", "$CLIENTS/$clientId/secret", ownerToken))

        oauth
            .clientCredentials(
                clientId,
                created["clientSecret"] as String,
                listOf("groups:read"),
            ).statusCode() shouldBe
            UNAUTHORIZED
        oauth
            .clientCredentials(
                clientId,
                rotated["clientSecret"] as String,
                listOf("groups:read"),
            ).statusCode() shouldBe
            OK
    }

    @Test
    fun `scope changes apply to the next token`() {
        val created = oauth.json(oauth.call("POST", CLIENTS, ownerToken, client(listOf("groups:read"))))
        val clientId = created["clientId"] as String

        val change = client(listOf("npcs:read")) + ("version" to 0)
        oauth.json(oauth.call("PUT", "$CLIENTS/$clientId", ownerToken, change))["version"] shouldBe 1

        oauth
            .clientCredentials(
                clientId,
                created["clientSecret"] as String,
                listOf("groups:read"),
            ).statusCode() shouldBe
            BAD_REQUEST
        oauth.clientCredentials(clientId, created["clientSecret"] as String, listOf("npcs:read")).statusCode() shouldBe
            OK
    }

    @Test
    fun `a form from before somebody else's save is refused`() {
        val clientId = oauth.json(oauth.call("POST", CLIENTS, ownerToken, client(listOf("groups:read"))))["clientId"]
        val change = client(listOf("npcs:read")) + ("version" to 0)

        oauth.call("PUT", "$CLIENTS/$clientId", ownerToken, change).statusCode() shouldBe OK

        oauth.call("PUT", "$CLIENTS/$clientId", ownerToken, change).statusCode() shouldBe CONFLICT
    }

    // Both write the whole client, so a rename that had read it before brought the replaced secret back.
    @Test
    fun `a rename during a rotation keeps the new secret`() {
        val created = oauth.json(oauth.call("POST", CLIENTS, ownerToken, client(listOf("groups:read"))))
        val clientId = created["clientId"] as String
        val rename = mapOf("name" to "Renamed", "scopes" to listOf("groups:read"), "version" to 0)
        lateinit var renamed: CompletableFuture<HttpResponse<String>>

        val rotated =
            transactions.execute {
                val credentials = management.rotateSecret(Actor(ActorType.USER, owner.id.toString()), clientId)
                renamed = CompletableFuture.supplyAsync { oauth.call("PUT", "$CLIENTS/$clientId", ownerToken, rename) }
                runBlocking { eventually(10.seconds) { waitingForALock() shouldBe 1 } }
                credentials
            }

        renamed.get().statusCode() shouldBe OK
        val secrets = listOf(created["clientSecret"] as String, checkNotNull(rotated).clientSecret)
        secrets.map { oauth.clientCredentials(clientId, it, listOf("groups:read")).statusCode() } shouldBe
            listOf(UNAUTHORIZED, OK)
    }

    private fun waitingForALock(): Int {
        // Within a transaction PostgreSQL otherwise shows the activity as it was at the first look.
        jdbc.sql("select pg_stat_clear_snapshot()").query().singleRow()
        return jdbc
            .sql(
                """
                select count(*) from pg_stat_activity
                where wait_event_type = 'Lock' and query like '%oauth2_registered_client%'
                """.trimIndent(),
            ).query(Int::class.java)
            .single()
    }

    @Test
    fun `names no column could hold are refused`() {
        listOf("x".repeat(201), "CI\u0000", "  ").forEach { name ->
            val named = mapOf("name" to name, "scopes" to listOf("groups:read"))
            oauth.call("POST", CLIENTS, ownerToken, named).statusCode() shouldBe BAD_REQUEST
        }
    }

    @Test
    fun `deleted clients get no tokens, and first-party apps cannot be deleted`() {
        val created = oauth.json(oauth.call("POST", CLIENTS, ownerToken, client(listOf("groups:read"))))
        val clientId = created["clientId"] as String

        oauth.call("DELETE", "$CLIENTS/$clientId", ownerToken).statusCode() shouldBe NO_CONTENT

        oauth
            .clientCredentials(
                clientId,
                created["clientSecret"] as String,
                listOf("groups:read"),
            ).statusCode() shouldBe
            UNAUTHORIZED
        listOf(FirstPartyClients.WEB, FirstPartyClients.GRAFANA).forEach {
            oauth.call("DELETE", "$CLIENTS/$it", ownerToken).statusCode() shouldBe CONFLICT
        }
    }

    private fun client(scopes: List<String>) = mapOf("name" to "CI pipeline", "scopes" to scopes)

    private companion object {
        const val CLIENTS = "/api/v1/oauth-clients"
        const val OK = 200
        const val NO_CONTENT = 204
        const val BAD_REQUEST = 400
        const val UNAUTHORIZED = 401
        const val FORBIDDEN = 403
        const val CONFLICT = 409
    }
}
