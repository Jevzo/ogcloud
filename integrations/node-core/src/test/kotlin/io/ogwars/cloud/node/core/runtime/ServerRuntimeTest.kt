package io.ogwars.cloud.node.core.runtime

import io.ogwars.cloud.contracts.NodeErrors
import io.ogwars.cloud.contracts.PermissionNodes
import io.ogwars.cloud.contracts.SaveHold
import io.ogwars.cloud.contracts.events.v1.ChatRulesUpdated
import io.ogwars.cloud.contracts.events.v1.HiddenArrival
import io.ogwars.cloud.contracts.events.v1.NodeBroadcast
import io.ogwars.cloud.contracts.events.v1.NodeCommand
import io.ogwars.cloud.contracts.events.v1.NpcUpdated
import io.ogwars.cloud.contracts.events.v1.PlayerPermissionsUpdated
import io.ogwars.cloud.contracts.events.v1.PortalsUpdated
import io.ogwars.cloud.contracts.events.v1.ServerState
import io.ogwars.cloud.contracts.events.v1.TransferRequested
import io.ogwars.cloud.contracts.node.v1.ChatRule
import io.ogwars.cloud.contracts.node.v1.Delivery
import io.ogwars.cloud.contracts.node.v1.LiveChannelDelivery
import io.ogwars.cloud.contracts.node.v1.PermissionGroup
import io.ogwars.cloud.contracts.node.v1.PlayerLocation
import io.ogwars.cloud.contracts.node.v1.PlayerProfile
import io.ogwars.cloud.contracts.node.v1.ServerCommandResult
import io.ogwars.cloud.contracts.node.v1.ServerInfo
import io.ogwars.cloud.contracts.node.v1.SessionRequest
import io.ogwars.cloud.contracts.node.v1.Welcome
import io.ogwars.cloud.contracts.node.v1.WordCheck
import io.ogwars.cloud.node.core.forwarding.ForwardedLogin
import io.ogwars.cloud.node.core.query.FakeQueries
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.text.StoredTexts
import io.ogwars.cloud.node.core.visibility.HiddenLogin
import io.ogwars.cloud.sdk.GameState
import io.ogwars.cloud.sdk.GroupType
import io.ogwars.cloud.sdk.LiveMessage
import io.ogwars.cloud.sdk.OgCloudException
import io.ogwars.cloud.sdk.RoutingStrategy
import io.ogwars.cloud.text.toPlain
import com.google.protobuf.ByteString
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CompletionException
import java.util.function.Consumer
import kotlin.io.path.createParentDirectories
import kotlin.io.path.writeText
import io.ogwars.cloud.contracts.events.v1.GroupType as ProtoGroupType

class ServerRuntimeTest {
    private val messages = Messages.load()
    private val platform = FakeServerPlatform()
    private val queries = FakeQueries()
    private val scheduler = ManualScheduler()
    private lateinit var session: FakeSession
    private val runtime =
        ServerRuntime(
            NodeIdentity("s-1", "lobby", GroupType.DYNAMIC, 50),
            platform,
            queries,
            messages,
            StoredTexts(),
            scheduler.executor,
            Runnable::run,
            mockk(),
        ) { listener -> FakeSession(listener).also { session = it } }
    private val api = runtime.api
    private val steve = UUID.randomUUID()

    @Test
    fun `chat rules are loaded on every Welcome and change, and the gateway hears of what one held back`() {
        val rule = ChatRule.newBuilder().setRuleId("r-1").setPunishes(true)
        queries.chatRules += rule.setWords(WordCheck.newBuilder().addWords("idiot")).build()
        runtime.writing.said(steve, "idiot") shouldBe null

        session.listener.welcomed(Welcome.getDefaultInstance())
        (runtime.writing.said(steve, "idiot") != null) shouldBe true
        session.sent
            .single { it.hasHeldMessage() }
            .heldMessage.ruleId shouldBe "r-1"

        queries.chatRules.clear()
        session.listener.broadcast(
            NodeBroadcast.newBuilder().setChatRules(ChatRulesUpdated.getDefaultInstance()).build(),
        )
        runtime.writing.said(steve, "idiot") shouldBe null
    }

    @Test
    fun `a stopping server lets go of its worlds`(
        @TempDir data: Path,
    ) {
        var now = 0L
        val world = FakeWorld(true).also { platform.loadedWorlds += it }
        val files = ManualScheduler()
        val stopping =
            ServerRuntime(
                NodeIdentity("s-1", "smp", GroupType.STATIC, 50),
                platform,
                queries,
                messages,
                StoredTexts(),
                ManualScheduler().executor,
                Runnable::run,
                mockk(),
                data,
                files.executor,
                { now },
            ) { FakeSession(it) }
        stopping.start()
        data.resolve(SaveHold.REQUEST_FILE).createParentDirectories().writeText("first")

        files.runAll()
        platform.tick()
        world.autoSave shouldBe false

        stopping.close()
        world.autoSave shouldBe true
        verify { files.executor.shutdown() }
    }

    init {
        runtime.start()
        session.listener.welcomed(Welcome.getDefaultInstance())
    }

    @Test
    fun `heartbeats report the platform's numbers`() {
        platform.players += List(3) { OnlinePlayer(UUID.randomUUID(), "p$it", "s-1") }
        scheduler.runAll()

        val heartbeat = session.sent.last { it.hasHeartbeat() }.heartbeat
        heartbeat.players shouldBe 3
        heartbeat.maxPlayers shouldBe 50
        heartbeat.tps shouldBe 19.9
    }

    // The first heartbeat makes the server RUNNING, and players sent to one still loading its worlds were cut off.
    @Test
    fun `a server that takes no players yet sends no heartbeat`() {
        platform.loading = true
        scheduler.runAll()
        session.sent.none { it.hasHeartbeat() } shouldBe true

        platform.loading = false
        scheduler.runAll()
        session.sent.count { it.hasHeartbeat() } shouldBe 1
    }

    @Test
    fun `server requests complete with the new id or fail in the catalog's words`() {
        session.result = ServerCommandResult.newBuilder().setServerId("s-2").build()
        api.requestServer("bedwars").join() shouldBe "s-2"
        session.commands
            .last()
            .request.groupId shouldBe "bedwars"

        session.result = ServerCommandResult.newBuilder().setError(NodeErrors.NOT_PERMITTED).build()
        shouldThrow<CompletionException> { api.requestServer("bedwars").join() }
            .cause
            .shouldBeInstanceOf<OgCloudException>()
            .message shouldBe messages.text(Message.ERROR_NOT_PERMITTED).toPlain()
    }

    @Test
    fun `plugins find players, but nobody who hides`() {
        val seen =
            PlayerLocation
                .newBuilder()
                .setPlayerUuid(steve.toString())
                .setPlayerName("Steve")
                .setServerId("s-2")
        queries.players += seen.build()
        api
            .findPlayer(steve)
            .join()
            .map { it.serverId }
            .get() shouldBe Optional.of("s-2")

        queries.players[0] = seen.setHidden(true).build()

        listOf(api.findPlayer(steve), api.findPlayer("Steve")).map { it.join() } shouldBe List(2) { Optional.empty() }
    }

    @Test
    fun `lookups that cannot be answered fail with the SDK's own exception`() {
        queries.down = true

        listOf(
            { api.servers() },
            { api.servers("lobby") },
            { api.server("s-2") },
            { api.findPlayer(steve) },
            { api.findPlayer("Steve") },
        ).forEach { lookup ->
            shouldThrow<CompletionException> { lookup().join() }
                .cause
                .shouldBeInstanceOf<OgCloudException>()
                .message shouldBe messages.text(Message.ERROR_UNAVAILABLE).toPlain()
        }
    }

    @Test
    fun `a rank is asked for while the player is elsewhere, and known at once for one who is here`() {
        api.rank(steve).join() shouldBe Optional.empty()

        queries.permissionGroups["vip"] =
            PermissionGroup
                .newBuilder()
                .setPermissionGroupId("vip")
                .setName("VIP")
                .setWeight(50)
                .setChatPrefix("<gold>VIP ")
                .setTabPrefix("<gold>V ")
                .setNameFormat("<gold>{name}")
                .build()
        queries.profiles[steve] =
            PlayerProfile
                .newBuilder()
                .setPlayerName("Steve")
                .setPermissionGroupId("vip")
                .build()
        val rank = api.rank(steve).join().get()
        listOf(rank.id, rank.name, rank.weight, rank.chatPrefix, rank.tabPrefix, rank.nameFormat) shouldBe
            listOf("vip", "VIP", 50, "<gold>VIP ", "<gold>V ", "<gold>{name}")

        runtime.joined(steve).join()
        queries.profiles.clear()
        api
            .rank(steve)
            .getNow(Optional.empty())
            .get()
            .id shouldBe "vip"
    }

    @Test
    fun `a server goes by the name the dashboard shows`() {
        queries.servers +=
            ServerInfo
                .newBuilder()
                .setServerId("s-2")
                .setDisplayName("bedwars-7cd2c8")
                .setGroupId("bedwars")
                .setGroupType(ProtoGroupType.GROUP_TYPE_DYNAMIC)
                .setState(ServerState.SERVER_STATE_RUNNING)
                .build()
        api
            .server("s-2")
            .join()
            .get()
            .displayName shouldBe "bedwars-7cd2c8"
    }

    @Test
    fun `the game state reaches the gateway now and with every heartbeat`() {
        api.gameState = GameState.INGAME
        scheduler.runAll()

        session.sent
            .filter { it.hasGameState() }
            .map { it.gameState.gameState.name } shouldContainExactly listOf("GAME_STATE_INGAME")
        session.sent
            .last { it.hasHeartbeat() }
            .heartbeat.gameState.name shouldBe "GAME_STATE_INGAME"
    }

    @Test
    fun `template pushes and stops target this server`() {
        api.pushTemplate().join()
        api.stop().join()

        session.commands.map { it.commandCase.name } shouldContainExactly listOf("PUSH_TEMPLATE", "STOP")
        session.commands.map { it.serverId } shouldContainExactly listOf("", "")
    }

    @Test
    fun `transfers go out on the session and fail while disconnected`() {
        platform.players += OnlinePlayer(steve, "Steve", "s-1")
        api.transferPlayerToGroup(steve, "bedwars", RoutingStrategy.MOST_FILLED).join()
        session.sent
            .last()
            .transfer.routingStrategy.name shouldBe "ROUTING_STRATEGY_MOST_FILLED"

        session.connected = false
        shouldThrow<CompletionException> { api.transferPlayer(steve, "s-2").join() }
            .cause
            .shouldBeInstanceOf<OgCloudException>()
    }

    @Test
    fun `a backend moves only the players on it (D-0296)`() {
        listOf(
            api.transferPlayer(steve, "s-2"),
            api.transferPlayerToGroup(steve, "bedwars", null),
        ).forEach { transfer ->
            shouldThrow<CompletionException> { transfer.join() }
                .cause
                .shouldBeInstanceOf<OgCloudException>()
                .message shouldBe messages.text(Message.ERROR_NOT_OWN_SERVER).toPlain()
        }
        session.sent.none { it.hasTransfer() } shouldBe true
    }

    @Test
    fun `a backend kicks only the players on it, with a valid tag text (D-0208)`() {
        platform.players += OnlinePlayer(steve, "Steve", "s-1")

        api.kickPlayer(steve, "<red>Banned").join()
        session.sent.last().transfer.let {
            it.playerUuid shouldBe steve.toString()
            it.kickMessage shouldBe "<red>Banned"
        }
        val sent = session.sent.size
        shouldThrow<CompletionException> { api.kickPlayer(UUID.randomUUID(), "Bye").join() }
            .cause
            .shouldBeInstanceOf<OgCloudException>()
            .message shouldBe messages.text(Message.ERROR_NOT_OWN_SERVER).toPlain()
        shouldThrow<IllegalArgumentException> { api.kickPlayer(steve, "<frog>Bye") }
        shouldThrow<IllegalArgumentException> { api.kickPlayer(steve, " ") }
        session.sent.size shouldBe sent
    }

    @Test
    fun `console commands run on the platform and report whether it knew them`() {
        session.listener
            .deliver(command("say hi"))
            .join()
            .success shouldBe true
        session.listener
            .deliver(command("unknown"))
            .join()
            .success shouldBe false
        platform.consoleCommands shouldContainExactly listOf("say hi", "unknown")
    }

    @Test
    fun `a joined player's rank loads, and a rank change refreshes it`() {
        queries.permissionGroups["default"] = PermissionGroup.newBuilder().setPermissionGroupId("default").build()
        queries.permissionGroups["vip"] = PermissionGroup.newBuilder().setPermissionGroupId("vip").build()
        queries.profiles[steve] = profile("default", 1)
        runtime.joined(steve).join()

        queries.profiles[steve] = profile("vip", 2)
        session.listener.broadcast(
            NodeBroadcast
                .newBuilder()
                .setPlayerPermissions(
                    PlayerPermissionsUpdated.newBuilder().setPlayerUuid(steve.toString()).setVersion(2),
                ).build(),
        )

        runtime.permissions
            .rank(steve)
            ?.group
            ?.permissionGroupId shouldBe "vip"
        platform.rankChanges shouldContainExactly listOf(setOf(steve), setOf(steve))
    }

    private fun arrives(
        player: UUID,
        hidden: HiddenLogin?,
    ) = runtime.arriving(ForwardedLogin("host", "203.0.113.7", player, "[]", hidden))

    @Test
    fun `a hidden moderator comes onto a full server, counts nowhere and stands beside whom they came for`() {
        val moderator = UUID.randomUUID()
        platform.players += List(50) { OnlinePlayer(UUID.randomUUID(), "p$it", "s-1") }
        platform.players += OnlinePlayer(steve, "Steve", "s-1")
        arrives(moderator, HiddenLogin(3, steve))

        runtime.admitsPastLimit(moderator) shouldBe true
        platform.players += OnlinePlayer(moderator, "Rita", "s-1")
        runtime.joined(moderator)
        runtime.joined(moderator)
        scheduler.runAll()

        platform.besides shouldContainExactly listOf(moderator to steve)
        session.sent
            .last { it.hasHeartbeat() }
            .heartbeat.players shouldBe 51

        // Their place is still free, but not two of them.
        val late = UUID.randomUUID()
        runtime.admitsPastLimit(late) shouldBe false
        platform.players.removeAll(platform.players.take(2))
        runtime.admitsPastLimit(late) shouldBe true
    }

    @Test
    fun `a moderator who hid here is still hidden as the server says goodbye`() {
        val nodes = listOf(PermissionNodes.MOD_VANISH)
        queries.permissionGroups["team"] =
            PermissionGroup
                .newBuilder()
                .setPermissionGroupId("team")
                .addAllPermissions(nodes)
                .build()
        queries.profiles[steve] = profile("team", 2).toBuilder().setHidden(true).build()
        runtime.joined(steve).join()

        runtime.left(steve)

        runtime.permissions.rank(steve) shouldBe null
        runtime.visibility.isHidden(steve) shouldBe true
    }

    @Test
    fun `players without a mark are bound by the limit, and a later login without one shows them again`() {
        arrives(steve, HiddenLogin(3))
        runtime.visibility.isHidden(steve) shouldBe true
        arrives(steve, null)

        runtime.visibility.isHidden(steve) shouldBe false
        runtime.admitsPastLimit(steve) shouldBe false
    }

    @Test
    fun `a moderator who is here already hides first, then goes beside the player`() {
        val moderator = UUID.randomUUID()
        platform.players += OnlinePlayer(moderator, "Rita", "s-1")
        val arrival = HiddenArrival.newBuilder().setBesidePlayerUuid(steve.toString()).setProfileVersion(4)
        val transfer = TransferRequested.newBuilder().setPlayerUuid(moderator.toString()).setHiddenArrival(arrival)
        val delivery = Delivery.newBuilder().setTransfer(transfer).build()

        session.listener
            .deliver(delivery)
            .join()
            .success shouldBe false
        platform.messages.map { it.second } shouldContainExactly listOf(messages.text(Message.CASE_JOIN_FAILED))
        platform.players += OnlinePlayer(steve, "Steve", "s-1")
        session.listener
            .deliver(delivery)
            .join()
            .success shouldBe true

        runtime.visibility.isHidden(moderator) shouldBe true
        platform.rankChanges shouldContainExactly List(2) { setOf(moderator) }
        platform.besides shouldContainExactly List(2) { moderator to steve }
    }

    @Test
    fun `a whisper to a hidden moderator goes to nobody, by whatever it calls them`() {
        platform.players += OnlinePlayer(steve, "Steve", "s-1")
        val moderator = UUID.randomUUID()
        platform.players += OnlinePlayer(moderator, "Rita", "s-1")
        arrives(moderator, HiddenLogin(3))

        listOf("/minecraft:tell rita hi you", "msg \"Rita\" hi", "/W $moderator hi").map {
            runtime.toNobody(steve, it)
        } shouldBe listOf("/minecraft:tell - hi you", "msg - hi", "/W - hi")
        listOf("/tell Steve hi", "/tell Nobody hi", "/warp Rita hi", "/tell Rita", "/tell Rita ").forEach {
            runtime.toNobody(steve, it) shouldBe null
        }
        runtime.toNobody(moderator, "/tell Rita hi") shouldBe null
    }

    @Test
    fun `every Welcome lets the platform reload what the gateway does not replay`() {
        session.listener.welcomed(Welcome.getDefaultInstance())

        platform.npcChanges shouldBe 2
        platform.portalChanges shouldBe 2
    }

    @Test
    fun `changed NPCs and portals reach the platform`() {
        session.listener.broadcast(NodeBroadcast.newBuilder().setNpc(NpcUpdated.newBuilder().setNpcId("n-1")).build())
        platform.npcChanges shouldBe 2
        platform.portalChanges shouldBe 1

        session.listener.broadcast(NodeBroadcast.newBuilder().setPortals(PortalsUpdated.getDefaultInstance()).build())
        platform.npcChanges shouldBe 2
        platform.portalChanges shouldBe 2
    }

    @Test
    fun `live channels subscribe once per channel and deliver to every listener`() {
        val received = mutableListOf<String>()
        val first = api.liveChannels.subscribe("party") { received += "first:" + String(it.payload()) }
        val second = api.liveChannels.subscribe("party") { _: LiveMessage -> error("a broken listener") }
        api.liveChannels.subscribe("party") { received += "third:" + it.typeId }
        session.listener.liveMessage(
            LiveChannelDelivery
                .newBuilder()
                .setChannel("party")
                .setTypeId("invite")
                .setPayload(ByteString.copyFromUtf8("hi"))
                .build(),
        )
        first.close()
        second.close()

        received shouldContainExactly listOf("first:hi", "third:invite")
        session.subscriptions shouldContainExactly listOf("+party")
    }

    @Test
    fun `the last listener to leave unsubscribes, and a new one subscribes again`() {
        val first = api.liveChannels.subscribe("party") { }
        val second = api.liveChannels.subscribe("party") { }

        first.close()
        second.close()
        api.liveChannels.subscribe("party") { }

        session.subscriptions shouldContainExactly listOf("+party", "-party", "+party")
    }

    @Test
    fun `closing a subscription twice leaves another one of the same listener alone`() {
        val received = mutableListOf<String>()
        val listener = Consumer<LiveMessage> { received += it.typeId }
        val first = api.liveChannels.subscribe("party", listener)
        api.liveChannels.subscribe("party", listener)

        repeat(2) { first.close() }
        session.listener.liveMessage(
            LiveChannelDelivery
                .newBuilder()
                .setChannel("party")
                .setTypeId("invite")
                .build(),
        )

        received shouldContainExactly listOf("invite")
        session.subscriptions shouldContainExactly listOf("+party")
    }

    @Test
    fun `every listener gets its own copy of the payload`() {
        val seen = mutableListOf<String>()
        api.liveChannels.subscribe("party") { it.payload().fill(0) }
        api.liveChannels.subscribe("party") { seen += String(it.payload()) }

        session.listener.liveMessage(
            LiveChannelDelivery
                .newBuilder()
                .setChannel("party")
                .setPayload(ByteString.copyFromUtf8("hi"))
                .build(),
        )

        seen shouldContainExactly listOf("hi")
    }

    @Test
    fun `live channel names and payloads are checked before they leave`() {
        shouldThrow<IllegalArgumentException> { api.liveChannels.publish("Party!", "t", ByteArray(1)) }
        shouldThrow<IllegalArgumentException> { api.liveChannels.publish("party", "t", ByteArray(65_537)) }
        shouldThrow<IllegalArgumentException> { api.liveChannels.publish("party", "", ByteArray(1)) }

        api.liveChannels.publish("party", "t", ByteArray(1))
        session.sent.last().messageCase shouldBe SessionRequest.MessageCase.LIVE_PUBLISH
    }

    private fun command(text: String) =
        Delivery.newBuilder().setCommand(NodeCommand.newBuilder().setAll(true).setCommand(text)).build()

    private fun profile(
        group: String,
        version: Long,
    ) = PlayerProfile
        .newBuilder()
        .setPlayerUuid(steve.toString())
        .setPermissionGroupId(group)
        .setVersion(version)
        .build()
}
