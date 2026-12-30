package io.ogwars.cloud.api.live

import io.ogwars.cloud.apitest.ApiTest
import io.ogwars.cloud.apitest.KafkaProbe
import io.ogwars.cloud.apitest.OAuthHttp
import io.ogwars.cloud.apitest.TestPlayers
import io.ogwars.cloud.apitest.TestUsers
import io.ogwars.cloud.contracts.events.v1.ServerCommand
import io.ogwars.cloud.contracts.events.v1.TransferRequested
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.permission.PlayerRank
import io.ogwars.cloud.domain.server.ServerState
import io.ogwars.cloud.domain.server.ServerVitals
import io.ogwars.cloud.domain.server.T0
import io.ogwars.cloud.domain.server.server
import io.ogwars.cloud.domain.session.PlayerSession
import io.ogwars.cloud.domain.store.CrashFailureStore
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.PermissionGroupStore
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.ServerStateStore
import io.ogwars.cloud.domain.store.SessionStore
import io.ogwars.cloud.domain.store.StartFailure
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.domain.user.ApiPermission
import io.ogwars.cloud.domain.user.BuiltInRole
import io.ogwars.cloud.messaging.KafkaTopics
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.security.crypto.password.PasswordEncoder
import java.time.Duration
import java.time.Instant
import java.util.UUID

@ApiTest
class LiveDataTest(
    @LocalServerPort port: Int,
    @Autowired users: WebUserStore,
    @Autowired passwords: PasswordEncoder,
    @Autowired private val groups: GroupStore,
    @Autowired private val servers: ServerStateStore,
    @Autowired private val sessions: SessionStore,
    @Autowired private val players: PlayerStore,
    @Autowired private val failures: CrashFailureStore,
    @Autowired private val permissionGroups: PermissionGroupStore,
    @Autowired private val jdbc: JdbcClient,
    @Value("\${ogcloud.kafka.bootstrap-servers}") kafka: String,
) {
    private val oauth = OAuthHttp(port)
    private val probe = KafkaProbe(kafka)
    private val testUsers = TestUsers(users, passwords)
    private val admin = testUsers.token(testUsers.create(BuiltInRole.ADMIN.id))
    private val groupId = "live-${UUID.randomUUID().toString().take(SUFFIX)}"

    init {
        groups.create(group(id = groupId))
    }

    @Test
    fun `servers are listed from the live state and filtered`() {
        val runningServer =
            server(
                group = groupId,
                id = UUID.randomUUID(),
                lastHeartbeatAt = Instant.now(),
                vitals = ServerVitals(19.9, null, 512, 1_024),
            )
        val running = servers.create(runningServer)
        servers.create(
            server(group = groupId, id = UUID.randomUUID(), state = ServerState.STARTING),
        )

        val listed = oauth.jsonList(oauth.call("GET", "$SERVERS?groupId=$groupId&state=RUNNING", admin))

        running shouldBe true
        listed.size shouldBe 1
        val shown = listed.single() as Map<*, *>
        shown["displayName"] shouldBe runningServer.displayName
        shown["vitals"] shouldBe
            mapOf("tps" to 19.9, "mspt" to null, "memoryUsedBytes" to 512, "memoryMaxBytes" to 1_024)
        oauth.call("GET", "$SERVERS/${UUID.randomUUID()}", admin).statusCode() shouldBe NOT_FOUND
    }

    @Test
    fun `a server request waits for the EULA, then reaches the controller`() {
        jdbc.sql("update network_settings set eula_accepted_at = null").update()
        oauth.call("POST", SERVERS, admin, mapOf("groupId" to groupId)).statusCode() shouldBe CONFLICT

        jdbc.sql("update network_settings set eula_accepted_at = now()").update()
        val requested = oauth.call("POST", SERVERS, admin, mapOf("groupId" to groupId))

        requested.statusCode() shouldBe ACCEPTED
        val serverId = oauth.json(requested)["serverId"] as String
        probe.received(KafkaTopics.SERVER_COMMAND) {
            ServerCommand.parseFrom(it).let { c ->
                c.serverId == serverId &&
                    c.hasRequest()
            }
        } shouldBe
            true
    }

    @Test
    fun `a STATIC group gets no second server`() {
        jdbc.sql("update network_settings set eula_accepted_at = now()").update()
        val static = "$groupId-smp"
        groups.create(group(GroupType.STATIC, id = static))

        oauth.call("POST", SERVERS, admin, mapOf("groupId" to static)).statusCode() shouldBe ACCEPTED
        servers.create(server(group = static, id = UUID.randomUUID(), groupType = GroupType.STATIC))
        oauth.call("POST", SERVERS, admin, mapOf("groupId" to static)).statusCode() shouldBe CONFLICT
    }

    @Test
    fun `stops, kills and template pushes go to existing servers only`() {
        val backend = UUID.randomUUID()
        val proxy = UUID.randomUUID()
        servers.create(server(group = groupId, id = backend))
        servers.create(server(group = groupId, id = proxy, groupType = GroupType.PROXY))

        oauth.call("POST", "$SERVERS/$backend/stop", admin).statusCode() shouldBe ACCEPTED
        oauth.call("POST", "$SERVERS/$backend/kill", admin).statusCode() shouldBe ACCEPTED
        oauth.call("POST", "$SERVERS/$backend/template-push", admin).statusCode() shouldBe ACCEPTED
        oauth.call("POST", "$SERVERS/$proxy/template-push", admin).statusCode() shouldBe ACCEPTED
        oauth.call("POST", "$SERVERS/${UUID.randomUUID()}/stop", admin).statusCode() shouldBe NOT_FOUND
        probe.received(KafkaTopics.SERVER_COMMAND) {
            ServerCommand.parseFrom(it).let { c ->
                c.serverId ==
                    backend.toString() &&
                    c.hasKill()
            }
        } shouldBe
            true
    }

    @Test
    fun `console commands name a valid target`() {
        oauth.call("POST", COMMANDS, admin, command("ALL", null, "say hi")).statusCode() shouldBe ACCEPTED
        oauth.call("POST", COMMANDS, admin, command("GROUP", groupId, "/say hi")).statusCode() shouldBe ACCEPTED
        oauth.call("POST", COMMANDS, admin, command("SERVER", null, "say hi")).statusCode() shouldBe BAD_REQUEST
        oauth.call("POST", COMMANDS, admin, command("GROUP", "unknown-group", "say hi")).statusCode() shouldBe NOT_FOUND
        oauth.call("POST", COMMANDS, admin, command("ALL", null, " / ")).statusCode() shouldBe BAD_REQUEST
    }

    @Test
    fun `online and known players are listed in pages`() {
        val ids = (1..3).map { UUID.randomUUID() }.sorted()
        val server = UUID.randomUUID()
        ids.forEachIndexed { index, uuid ->
            online(uuid, "Pager${index}x${uuid.toString().take(4)}", server.takeIf { index == 1 })
        }

        val first = oauth.json(oauth.call("GET", "$PLAYERS?limit=1", admin))
        val known = oauth.json(oauth.call("GET", "$PLAYERS/known?name=pager1x&limit=10", admin))
        val searched = oauth.json(oauth.call("GET", "$PLAYERS?name=PAGER2X&limit=10", admin))
        val onServer = oauth.json(oauth.call("GET", "$PLAYERS?serverId=$server&limit=10", admin))

        (first["items"] as List<*>).size shouldBe 1
        val knownPlayer = (known["items"] as List<*>).single() as Map<*, *>
        knownPlayer["uuid"] shouldBe ids[1].toString()
        (knownPlayer["session"] as Map<*, *>)["serverId"] shouldBe server.toString()
        // Online players are searched by name too, ignoring case (D-0223).
        (searched["items"] as List<*>).map { (it as Map<*, *>)["uuid"] } shouldContainExactly
            listOf(ids[2].toString())
        // And by the server they are on (D-0232).
        (onServer["items"] as List<*>).map { (it as Map<*, *>)["uuid"] } shouldContainExactly listOf(ids[1].toString())
        val profile = oauth.json(oauth.call("GET", "$PLAYERS/${ids[0]}", admin))
        (profile["session"] as Map<*, *>)["permissionGroupId"] shouldBe "default"
    }

    @Test
    fun `known players are listed by the rank they hold`() {
        val testPlayers = TestPlayers(players, permissionGroups, sessions)
        val rank = testPlayers.rank()
        val holders = List(3) { testPlayers.create(rank).uuid.toString() }.sorted()
        testPlayers.create()

        val first = known("permissionGroupId=$rank&limit=2")
        val second = known("permissionGroupId=$rank&limit=2&cursor=${first["nextCursor"]}")

        uuids(first) + uuids(second) shouldContainExactly holders
        uuids(known("permissionGroupId=$rank&name=nobody")) shouldBe emptyList()
    }

    @Test
    fun `transfers need an online player and exactly one destination`() {
        val player = UUID.randomUUID()
        online(player, "Mover${player.toString().take(6)}")
        val offline = UUID.randomUUID()

        move(player, transfer(groupId)) shouldBe ACCEPTED
        move(offline, transfer(groupId)) shouldBe CONFLICT
        move(player, transfer()) shouldBe BAD_REQUEST
        move(player, transfer(groupId) + ("serverId" to UUID.randomUUID())) shouldBe BAD_REQUEST
        probe.received(
            KafkaTopics.PLAYER_TRANSFER,
        ) { TransferRequested.parseFrom(it).playerUuid == player.toString() } shouldBe
            true
    }

    @Test
    fun `everybody on a server is moved or kicked with a text the game can show`() {
        val from = server(group = groupId, id = UUID.randomUUID()).also(servers::create)
        val path = "$SERVERS/${from.id}/transfer-all"

        fun kick(message: String) = transfer() + ("kickMessage" to message)

        oauth.call("POST", path, admin, kick("<red>bye")).statusCode() shouldBe ACCEPTED
        oauth.call("POST", path, admin, kick("bye") + ("groupId" to groupId)).statusCode() shouldBe BAD_REQUEST
        // A tag text, checked like a stored one (D-0206), and never blank.
        val invalid = oauth.call("POST", path, admin, kick("<frog>bye"))
        invalid.statusCode() shouldBe BAD_REQUEST
        (oauth.json(invalid)["textErrors"] as Map<*, *>).keys shouldBe setOf("kickMessage")
        oauth.call("POST", path, admin, kick(" ")).statusCode() shouldBe BAD_REQUEST
        probe.received(KafkaTopics.PLAYER_TRANSFER) {
            val sent = TransferRequested.parseFrom(it)
            sent.fromServerId == from.id.toString() && sent.kickMessage == "<red>bye"
        } shouldBe true
    }

    @Test
    fun `a routing strategy without a group to route in is refused`() {
        val from = server(group = groupId, id = UUID.randomUUID())
        val to = server(group = groupId, id = UUID.randomUUID())
        listOf(from, to).forEach(servers::create)
        val request =
            transfer(groupId) + mapOf("serverId" to to.id, "groupId" to null, "routingStrategy" to "BALANCED")

        val refused = oauth.call("POST", "$SERVERS/${from.id}/transfer-all", admin, request)

        refused.statusCode() shouldBe BAD_REQUEST
        oauth.json(refused)["detail"] shouldBe "routingStrategy picks a server of a groupId"
    }

    @Test
    fun `an empty filter filters nothing`() {
        listOf(SERVERS, "/api/v1/npcs", "/api/v1/logs/scaling", "/api/v1/overview/history").forEach {
            oauth.call("GET", "$it?groupId=", admin).statusCode() shouldBe OK
        }
    }

    @Test
    fun `nobody is moved onto a proxy`() {
        val player = UUID.randomUUID()
        online(player, "Proxied${player.toString().take(6)}")
        val proxies = "$groupId-px"
        groups.create(group(GroupType.PROXY, id = proxies))
        val proxy = server(group = proxies, id = UUID.randomUUID(), groupType = GroupType.PROXY)
        servers.create(proxy)

        listOf(
            transfer(proxies),
            transfer() + ("serverId" to proxy.id),
        ).forEach { move(player, it) shouldBe BAD_REQUEST }
    }

    @Test
    fun `everybody may search, but finds only what they may read`() {
        val templatesOnly = testUsers.token(testUsers.create(), listOf(ApiPermission.TEMPLATES_READ))

        val full = oauth.json(oauth.call("GET", "$SEARCH?q=${groupId.take(SEARCH_LENGTH)}", admin))
        val narrow = oauth.json(oauth.call("GET", "$SEARCH?q=${groupId.take(SEARCH_LENGTH)}", templatesOnly))

        full["groups"] as List<*> shouldContain groupId
        narrow["groups"] shouldBe null
        narrow["players"] shouldBe null
        narrow["servers"] shouldBe null
        oauth.call("GET", "$SEARCH?q=x", admin).statusCode() shouldBe BAD_REQUEST
    }

    @Test
    fun `servers are found by the names and ids everything shows`() {
        val server = server(group = groupId, id = UUID.randomUUID())
        servers.create(server)
        val id = server.id.toString()

        for (term in listOf(server.displayName, server.podName, id, id.take(SEARCH_LENGTH), id.replace("-", ""))) {
            found("servers", term).map { it["id"] } shouldBe listOf(id)
        }
        found("servers", "--") shouldBe emptyList()
    }

    @Test
    fun `a player is found by their exact name however many others start with it`() {
        val name = "Max${UUID.randomUUID().toString().take(SUFFIX)}"
        val exact = UUID(-1, -1)
        repeat(MORE_THAN_SHOWN) { online(UUID.randomUUID(), "${name}_$it") }
        players.recordSeen(exact, name, T0.minusSeconds(60), PlayerRank(exact, "default", null))

        found("players", name.lowercase()).first() shouldBe
            mapOf("uuid" to exact.toString(), "name" to name, "online" to false)
    }

    @Test
    fun `a paused group is resumed`() {
        val failure = StartFailure(T0, "server exited with 137 (OOMKilled)")
        failures.record(GroupId(groupId), UUID.randomUUID(), failure, Duration.ofMinutes(10))
        failures.pause(GroupId(groupId))
        lastFailure() shouldBe mapOf("at" to T0.toString(), "reason" to failure.reason)

        oauth.call("POST", "$GROUPS/$groupId/crash-loop/resume", admin).statusCode() shouldBe NO_CONTENT

        failures.isPaused(GroupId(groupId)) shouldBe false
        failures.failures(GroupId(groupId)) shouldBe emptyList()
        lastFailure() shouldBe null
    }

    @Test
    fun `viewers watch but do not command`() {
        val viewer = testUsers.token(testUsers.create(BuiltInRole.VIEWER.id))

        oauth.call("GET", SERVERS, viewer).statusCode() shouldBe OK
        oauth.call("POST", SERVERS, viewer, mapOf("groupId" to groupId)).statusCode() shouldBe FORBIDDEN
        oauth.call("POST", COMMANDS, viewer, command("ALL", null, "stop")).statusCode() shouldBe FORBIDDEN
    }

    private fun known(query: String) = oauth.json(oauth.call("GET", "$PLAYERS/known?$query", admin))

    private fun uuids(page: Map<*, *>) = (page["items"] as List<*>).map { (it as Map<*, *>)["uuid"] }

    private fun lastFailure(): Any? {
        val groups = oauth.json(oauth.call("GET", "/api/v1/overview", admin))["groups"] as List<*>
        return groups.map { it as Map<*, *> }.single { it["id"] == groupId }["lastFailure"]
    }

    private fun online(
        uuid: UUID,
        name: String,
        serverId: UUID? = null,
    ) {
        players.recordSeen(uuid, name, T0, PlayerRank(uuid, "default", null))
        sessions.put(PlayerSession(uuid, name, UUID.randomUUID(), serverId, "default", 0, T0))
    }

    private fun found(
        section: String,
        term: String,
    ) = (oauth.json(oauth.call("GET", "$SEARCH?q=$term", admin))[section] as List<*>).map { it as Map<*, *> }

    private fun command(
        target: String,
        id: String?,
        command: String,
    ) = mapOf("target" to target, "id" to id, "command" to command)

    private fun transfer(groupId: String? = null) =
        mapOf("serverId" to null, "groupId" to groupId, "routingStrategy" to null)

    private fun move(
        player: UUID,
        destination: Map<String, Any?>,
    ) = oauth.call("POST", "$PLAYERS/$player/transfer", admin, destination).statusCode()

    private companion object {
        const val SERVERS = "/api/v1/servers"
        const val PLAYERS = "/api/v1/players"
        const val COMMANDS = "/api/v1/commands"
        const val SEARCH = "/api/v1/search"
        const val GROUPS = "/api/v1/groups"
        const val SUFFIX = 8
        const val SEARCH_LENGTH = 9
        const val MORE_THAN_SHOWN = 11
        const val OK = 200
        const val ACCEPTED = 202
        const val NO_CONTENT = 204
        const val BAD_REQUEST = 400
        const val FORBIDDEN = 403
        const val NOT_FOUND = 404
        const val CONFLICT = 409
    }
}
