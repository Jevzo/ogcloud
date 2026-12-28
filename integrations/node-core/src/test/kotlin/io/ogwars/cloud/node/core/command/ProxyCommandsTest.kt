package io.ogwars.cloud.node.core.command

import io.ogwars.cloud.contracts.NodeErrors
import io.ogwars.cloud.contracts.events.v1.GroupType
import io.ogwars.cloud.contracts.events.v1.NetworkSettingsUpdated
import io.ogwars.cloud.contracts.events.v1.NodeBroadcast
import io.ogwars.cloud.contracts.events.v1.PermissionGroupUpdated
import io.ogwars.cloud.contracts.events.v1.ServerState
import io.ogwars.cloud.contracts.node.v1.AdminRequestResult
import io.ogwars.cloud.contracts.node.v1.GroupInfo
import io.ogwars.cloud.contracts.node.v1.PermissionGroup
import io.ogwars.cloud.contracts.node.v1.PlayerLocation
import io.ogwars.cloud.contracts.node.v1.PlayerProfile
import io.ogwars.cloud.contracts.node.v1.ServerCommandResult
import io.ogwars.cloud.contracts.node.v1.ServerInfo
import io.ogwars.cloud.contracts.node.v1.Welcome
import io.ogwars.cloud.contracts.toTimestamp
import io.ogwars.cloud.node.core.query.FakeQueries
import io.ogwars.cloud.node.core.runtime.FakeProxyPlatform
import io.ogwars.cloud.node.core.runtime.FakeSession
import io.ogwars.cloud.node.core.runtime.ManualScheduler
import io.ogwars.cloud.node.core.runtime.NodeIdentity
import io.ogwars.cloud.node.core.runtime.ProxyRuntime
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.text.StoredTexts
import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.text.toLegacy
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import io.ogwars.cloud.sdk.GroupType as SdkGroupType

class ProxyCommandsTest {
    private val now = Instant.parse("2026-11-03T12:00:00Z")
    private val messages = Messages.load()
    private val queries = FakeQueries()
    private lateinit var session: FakeSession
    private val runtime =
        ProxyRuntime(
            NodeIdentity("p-1", "proxy", SdkGroupType.PROXY, 100),
            FakeProxyPlatform(),
            queries,
            messages,
            StoredTexts(),
            ManualScheduler().executor,
            Runnable::run,
            Clock.fixed(now, ZoneOffset.UTC),
        ) { listener -> FakeSession(listener).also { session = it } }
    private val steve = UUID.randomUUID()
    private val admin = Admin(UUID.randomUUID())

    private class Admin(
        override val player: UUID?,
    ) : CommandSender {
        val replies = mutableListOf<RichText>()

        override fun hasPermission(node: String) = true

        override fun reply(text: RichText) {
            replies += text
        }
    }

    init {
        runtime.start()
        session.listener.welcomed(Welcome.getDefaultInstance())
        queries.servers +=
            ServerInfo
                .newBuilder()
                .setServerId("s-1")
                .setDisplayName("lobby-789abc")
                .setGroupId("lobby")
                .setGroupType(GroupType.GROUP_TYPE_DYNAMIC)
                .setHost("10.0.0.1")
                .setState(ServerState.SERVER_STATE_RUNNING)
                .setPlayers(3)
                .setMaxPlayers(50)
                .build()
        queries.groups += group("bedwars", GroupType.GROUP_TYPE_DYNAMIC)
        queries.players +=
            PlayerLocation
                .newBuilder()
                .setPlayerUuid(
                    steve.toString(),
                ).setPlayerName("Steve")
                .setServerId("s-1")
                .build()
    }

    private fun run(line: String) = runtime.commands.execute(admin, line.split(" "))

    private fun said(
        message: Message,
        vararg values: Pair<String, Any?>,
    ) = messages.prefixed(message, *values)

    @Test
    fun `network info shows the stored texts formatted`() {
        session.listener.broadcast(
            NodeBroadcast
                .newBuilder()
                .setNetworkSettings(
                    NetworkSettingsUpdated
                        .newBuilder()
                        .setVersion(2)
                        .setDefaultGroupId("lobby")
                        .setMotd("<green>Hi"),
                ).build(),
        )

        run("network info")

        admin.replies.map { it.toLegacy() } shouldContain "§8| §6OgCloud §7>§r §7MOTD: §aHi"
    }

    @Test
    fun `servers are listed and found by display name`() {
        run("server list")
        run("server info LOBBY-789ABC")

        admin.replies shouldContain
            said(
                Message.SERVER_LIST_ENTRY,
                "server" to "lobby-789abc",
                "state" to "RUNNING",
                "players" to 3,
                "max" to 50,
            )
        admin.replies shouldContain said(Message.SERVER_INFO_ID, "id" to "s-1")
    }

    @Test
    fun `server commands carry the acting player and report refusals in words`() {
        run("server stop lobby-789abc")
        session.result = ServerCommandResult.newBuilder().setError(NodeErrors.NOT_PERMITTED).build()
        run("server kill lobby-789abc")

        session.commands.map { it.serverId to it.actingPlayerUuid } shouldBe
            listOf("s-1" to admin.player.toString(), "s-1" to admin.player.toString())
        admin.replies shouldContain said(Message.SERVER_STOPPING, "server" to "lobby-789abc")
        admin.replies shouldContain said(Message.FAILED, "error" to messages.text(Message.ERROR_NOT_PERMITTED))
    }

    @Test
    fun `maintenance changes go to the gateway as admin requests`() {
        session.adminResult = AdminRequestResult.newBuilder().setError(NodeErrors.UNKNOWN_GROUP).build()
        run("group maintenance nowhere true")

        session.adminRequests
            .single()
            .groupMaintenance.groupId shouldBe "nowhere"
        admin.replies shouldContain said(Message.FAILED, "error" to messages.text(Message.ERROR_UNKNOWN_GROUP))
    }

    @Test
    fun `ranks are set with v1 durations, checked before they leave`() {
        run("perm player set Steve vip 1x")
        run("perm player set Steve vip 1d 12h")
        run("perm player set Steve vip -1")

        admin.replies shouldContain said(Message.DURATION_INVALID, "duration" to "1x")
        val (timed, permanent) = session.adminRequests.map { it.rank }
        timed.playerUuid shouldBe steve.toString()
        timed.duration.seconds shouldBe Duration.ofHours(36).seconds
        permanent.hasDuration() shouldBe false
    }

    @Test
    fun `a rank shows how long it has left`() {
        queries.profiles[steve] =
            PlayerProfile
                .newBuilder()
                .setPermissionGroupId("vip")
                .setRankExpiresAt(now.plus(Duration.ofDays(2)).toTimestamp())
                .build()

        run("perm player get steve")

        admin.replies shouldContain said(Message.PERM_PLAYER_EXPIRES, "remaining" to "2d")
    }

    @Test
    fun `who hides is offline for admins outside the team, not for the console`() {
        queries.players[0] =
            queries.players[0]
                .toBuilder()
                .setHidden(true)
                .build()
        val console = Admin(player = null)

        val lines = listOf("player find Steve", "player list lobby-789abc", "player transfer Steve bedwars")
        lines.forEach(::run)
        lines.take(2).forEach { runtime.commands.execute(console, it.split(" ")) }

        val unknown = said(Message.PLAYER_NOT_FOUND, "player" to "Steve")
        admin.replies shouldBe listOf(unknown, said(Message.PLAYER_LIST_EMPTY, "server" to "lobby-789abc"), unknown)
        session.adminRequests shouldBe emptyList()
        console.replies shouldContain said(Message.PLAYER_FIND_HEADER, "player" to "Steve")
        console.replies shouldContain said(Message.PLAYER_LIST_HEADER, "server" to "lobby-789abc", "count" to 1)
    }

    @Test
    fun `transfers go to a server or group, anything else is refused`() {
        run("player transfer Steve bedwars")
        run("player transfer Steve nowhere")

        val request = session.adminRequests.single()
        request.actingPlayerUuid shouldBe admin.player.toString()
        request.transfer.playerUuid shouldBe steve.toString()
        request.transfer.groupId shouldBe "bedwars"
        admin.replies shouldContain said(Message.PLAYER_TRANSFERRING, "player" to "Steve", "target" to "bedwars")
        admin.replies shouldContain said(Message.TARGET_NOT_FOUND, "target" to "nowhere")
    }

    @Test
    fun `an admin hears why the gateway refused a move`() {
        session.adminResult = AdminRequestResult.newBuilder().setError(NodeErrors.NOT_PERMITTED).build()

        run("player transfer Steve bedwars")

        admin.replies shouldBe listOf(said(Message.FAILED, "error" to messages.text(Message.ERROR_NOT_PERMITTED)))
    }

    @Test
    fun `the proxy's console moves players in nobody's name`() {
        runtime.commands.execute(Admin(player = null), "player transfer Steve bedwars".split(" "))

        session.adminRequests shouldBe emptyList()
        session.sent
            .single { it.hasTransfer() }
            .transfer.groupId shouldBe "bedwars"
    }

    @Test
    fun `nobody is sent to a proxy`() {
        queries.servers +=
            ServerInfo
                .newBuilder()
                .setServerId("p-1")
                .setDisplayName("proxy-1")
                .setGroupType(GroupType.GROUP_TYPE_PROXY)
                .build()
        queries.groups += group("proxy", GroupType.GROUP_TYPE_PROXY)

        run("player transfer Steve proxy-1")
        run("player transfer Steve proxy")

        session.sent.none { it.hasTransfer() } shouldBe true
        session.adminRequests shouldBe emptyList()
        admin.replies shouldBe
            listOf("proxy-1", "proxy").map { said(Message.TARGET_PROXY, "target" to it) }
    }

    @Test
    fun `groups, ranks and transfer targets are completed`() {
        queries.groups += group("proxy", GroupType.GROUP_TYPE_PROXY)
        queries.permissionGroups["vip"] = PermissionGroup.newBuilder().setPermissionGroupId("vip").build()
        session.listener.welcomed(Welcome.newBuilder().addAllServers(queries.servers).build())
        session.listener.broadcast(permissionGroup("staff", deleted = false))
        session.listener.broadcast(permissionGroup("vip", deleted = true))

        complete("group info ") shouldBe listOf("bedwars", "lobby", "proxy")
        complete("perm player set Steve ") shouldBe listOf("staff")
        complete("player transfer Steve ") shouldBe listOf("bedwars", "lobby", "lobby-789abc")
    }

    private fun complete(line: String) = runtime.commands.complete(admin, line.split(" "))

    private fun group(
        id: String,
        type: GroupType,
    ) = GroupInfo
        .newBuilder()
        .setGroupId(id)
        .setGroupType(type)
        .build()

    private fun permissionGroup(
        id: String,
        deleted: Boolean,
    ) = NodeBroadcast
        .newBuilder()
        .setPermissionGroup(PermissionGroupUpdated.newBuilder().setPermissionGroupId(id).setDeleted(deleted))
        .build()

    @Test
    fun `console commands name their target and the acting player`() {
        run("command group bedwars say hello")

        val request = session.sent.single { it.hasNodeCommand() }.nodeCommand
        request.actingPlayerUuid shouldBe admin.player.toString()
        request.command.groupId shouldBe "bedwars"
        request.command.command shouldBe "say hello"
    }

    @Test
    fun `console commands find a server by its name and refuse targets that do not exist`() {
        run("command server LOBBY-789abc say hello")
        run("command server nowhere say hello")
        run("command group nowhere say hello")

        session.sent
            .single { it.hasNodeCommand() }
            .nodeCommand.command.serverId shouldBe "s-1"
        admin.replies shouldBe
            listOf(
                said(Message.COMMAND_SENT, "command" to "say hello", "target" to "lobby-789abc"),
                said(Message.SERVER_NOT_FOUND, "server" to "nowhere"),
                said(Message.GROUP_NOT_FOUND, "group" to "nowhere"),
            )
    }
}
