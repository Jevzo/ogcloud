package io.ogwars.cloud.node.core.runtime

import io.ogwars.cloud.contracts.PermissionNodes
import io.ogwars.cloud.contracts.events.v1.AdminOutcome
import io.ogwars.cloud.contracts.events.v1.CaseAssigned
import io.ogwars.cloud.contracts.events.v1.CaseChanged
import io.ogwars.cloud.contracts.events.v1.CaseReported
import io.ogwars.cloud.contracts.events.v1.GroupType
import io.ogwars.cloud.contracts.events.v1.GroupUpdated
import io.ogwars.cloud.contracts.events.v1.HiddenArrival
import io.ogwars.cloud.contracts.events.v1.LinkCodeIssued
import io.ogwars.cloud.contracts.events.v1.NetworkSettingsUpdated
import io.ogwars.cloud.contracts.events.v1.NodeBroadcast
import io.ogwars.cloud.contracts.events.v1.PlayerPermissionsUpdated
import io.ogwars.cloud.contracts.events.v1.PunishmentKind
import io.ogwars.cloud.contracts.events.v1.ReplacedLogin
import io.ogwars.cloud.contracts.events.v1.ServerLifecycleChanged
import io.ogwars.cloud.contracts.events.v1.ServerState
import io.ogwars.cloud.contracts.events.v1.TransferRequested
import io.ogwars.cloud.contracts.node.v1.Delivery
import io.ogwars.cloud.contracts.node.v1.GroupInfo
import io.ogwars.cloud.contracts.node.v1.PermissionGroup
import io.ogwars.cloud.contracts.node.v1.PlayerProfile
import io.ogwars.cloud.contracts.node.v1.ResolveLoginResponse
import io.ogwars.cloud.contracts.node.v1.ServerInfo
import io.ogwars.cloud.contracts.node.v1.SessionRequest
import io.ogwars.cloud.contracts.node.v1.Welcome
import io.ogwars.cloud.node.core.MutableClock
import io.ogwars.cloud.node.core.command.RecordingSender
import io.ogwars.cloud.node.core.moderation.moderationSettings
import io.ogwars.cloud.node.core.moderation.punishment
import io.ogwars.cloud.node.core.query.FakeQueries
import io.ogwars.cloud.node.core.routing.Destination
import io.ogwars.cloud.node.core.routing.Route
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.text.StoredTexts
import io.ogwars.cloud.node.core.visibility.HiddenLogin
import io.ogwars.cloud.text.toLegacy
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.net.InetAddress
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import io.ogwars.cloud.sdk.GroupType as SdkGroupType

class ProxyRuntimeTest {
    private val messages = Messages.load()
    private val platform = FakeProxyPlatform()
    private val queries = FakeQueries()
    private val scheduler = ManualScheduler()
    private val clock = MutableClock(Instant.parse("2026-11-03T12:00:00Z"))
    private lateinit var session: FakeSession
    private val runtime =
        ProxyRuntime(
            NodeIdentity("p-1", "proxy", SdkGroupType.PROXY, MAX_PLAYERS),
            platform,
            queries,
            messages,
            StoredTexts(),
            scheduler.executor,
            Runnable::run,
            clock,
        ) { listener -> FakeSession(listener).also { session = it } }
    private val steve = UUID.randomUUID()
    private val address = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 7))
    private val admin = UUID.randomUUID()

    init {
        queries.permissionGroups["default"] = PermissionGroup.newBuilder().setPermissionGroupId("default").build()
        runtime.start()
        session.listener.welcomed(
            Welcome
                .newBuilder()
                .setNetworkSettings(NetworkSettingsUpdated.newBuilder().setVersion(1).setDefaultGroupId("lobby"))
                .addServers(server("l-1", "lobby"))
                .addServers(server("b-1", "bedwars"))
                .build(),
        )
        // The first Welcome's snapshot, with nobody online yet.
        session.sent.clear()
        platform.players += OnlinePlayer(steve, "Steve", "b-1")
        platform.players += OnlinePlayer(admin, "Admin", "l-1")
        platform.granted[admin] = mutableSetOf(PermissionNodes.NOTIFY, PermissionNodes.MAINTENANCE_BYPASS)
    }

    private fun server(
        id: String,
        group: String,
    ) = ServerInfo
        .newBuilder()
        .setServerId(id)
        .setDisplayName("$group-$id")
        .setGroupId(group)
        .setGroupType(GroupType.GROUP_TYPE_DYNAMIC)
        .setState(ServerState.SERVER_STATE_RUNNING)
        .setHost("10.0.0.1")
        .setMaxPlayers(50)
        .build()

    @Test
    fun `the welcome registers backends, opens the SDK and starts the heartbeat and snapshots`() {
        var ready = false
        runtime.api.onReady { ready = true }
        scheduler.runAll()

        session.started shouldBe true
        ready shouldBe true
        platform.registered shouldContainExactlyInAnyOrder listOf("l-1", "b-1")
        session.sent.map { it.messageCase } shouldContainExactly
            listOf(SessionRequest.MessageCase.HEARTBEAT, SessionRequest.MessageCase.PLAYER_SNAPSHOT)
        session.sent[1]
            .playerSnapshot.playersList
            .map { it.playerName to it.serverId } shouldContainExactlyInAnyOrder
            listOf("Steve" to "b-1", "Admin" to "l-1")
    }

    @Test
    fun `a reconnect tells the gateway at once where every player is`() {
        session.listener.welcomed(Welcome.newBuilder().addServers(server("b-1", "bedwars")).build())

        session.sent
            .single()
            .playerSnapshot.playersList
            .map { it.playerName to it.serverId } shouldContainExactlyInAnyOrder
            listOf("Steve" to "b-1", "Admin" to "l-1")
    }

    @Test
    fun `logins ask the controller and load the rank, and a gateway failure turns players away politely`() {
        queries.login =
            ResolveLoginResponse
                .newBuilder()
                .setAllowed(true)
                .setProfile(profile(steve))
                .build()
        runtime.login(steve, "Steve", address) { false }.join() shouldBe LoginDecision.Allowed
        queries.logins
            .single()
            .clientAddress
            .toByteArray() shouldBe address.address
        runtime.permissions
            .rank(steve)
            ?.group
            ?.permissionGroupId shouldBe "default"

        queries.login =
            ResolveLoginResponse
                .newBuilder()
                .setAllowed(false)
                .setKickMessage("<red>Maintenance")
                .build()
        denial(runtime.login(steve, "Steve", address) { false }.join()) shouldBe "§cMaintenance"

        queries.login = null
        runtime.login(steve, "Steve", address) { false }.join() shouldBe
            LoginDecision.Denied(messages.text(Message.KICK_LOGIN_FAILED))
    }

    @Test
    fun `a banned player reads why at the login`() {
        moderate()
        queries.login =
            ResolveLoginResponse
                .newBuilder()
                .setBan(punishment(PunishmentKind.PUNISHMENT_KIND_BAN, clock.now, Duration.ofDays(1)))
                .build()

        denial(runtime.login(steve, "Steve", address) { false }.join()) shouldBe
            "§cSteve is banned for Spam until 04.11.2026 13:00, 1 day left, #1042"
    }

    @Test
    fun `a ban ends the player's connection, also one that came during the login`() {
        moderate()
        playing(profile(steve))
        val ban = punishment(PunishmentKind.PUNISHMENT_KIND_BAN, clock.now, null)

        change(profile(steve).toBuilder().setBan(ban))
        platform.kicks.map { it.first } shouldContainExactly listOf(steve)

        platform.kicks.clear()
        runtime.joined(steve, "Steve")
        platform.kicks
            .single()
            .second
            .toLegacy() shouldStartWith "§cSteve is banned for Spam"
    }

    @Test
    fun `whoever is muted while they play hears it once, and once more when it is lifted`() {
        moderate()
        playing(profile(steve))
        val mute = punishment(PunishmentKind.PUNISHMENT_KIND_MUTE, clock.now, Duration.ofHours(1))

        change(profile(steve).toBuilder().setMute(mute))
        change(profile(steve).toBuilder().setMute(mute))
        change(profile(steve).toBuilder())

        platform.messages.map { it.second.toLegacy() } shouldContainExactly
            listOf(
                "§cSteve is muted for Spam until 03.11.2026 14:00, 1 hour left",
                messages.text(Message.PUNISHMENT_MUTE_OVER).toLegacy(),
            )
        platform.kicks shouldBe emptyList()
    }

    @Test
    fun `nobody hears of a mute they joined with, or of one that ran out`() {
        moderate()
        val mute = punishment(PunishmentKind.PUNISHMENT_KIND_MUTE, clock.now, Duration.ofHours(1))
        playing(profile(steve).toBuilder().setMute(mute).build())

        clock.advance(Duration.ofHours(1))
        change(profile(steve).toBuilder())

        platform.messages shouldBe emptyList()
    }

    @Test
    fun `a kick names its reason, and the moderator hears what became of it`() {
        moderate()
        val kick = punishment(PunishmentKind.PUNISHMENT_KIND_KICK, clock.now, null)

        val kicked = session.listener.deliver(transfer { setPlayerUuid(steve.toString()).setPunishment(kick) })
        val outcome =
            AdminOutcome
                .newBuilder()
                .setPlayerUuid(
                    admin.toString(),
                ).setSubjectName("Steve")
                .setPunished(kick)
        val told = session.listener.deliver(Delivery.newBuilder().setAdminOutcome(outcome).build())

        kicked.join().success shouldBe true
        platform.kicks.map { it.first to it.second.toLegacy() } shouldContainExactly
            listOf(steve to "§cSteve was kicked for Spam by Alex")
        told.join().success shouldBe true
        platform.messages.single().first shouldBe admin
    }

    @Test
    fun `the team hears of reports, but not whom they are about nor who wants no messages`() {
        val quiet = OnlinePlayer(UUID.randomUUID(), "Quiet", "l-1").also { platform.players += it }.uuid
        listOf(admin, steve, quiet).forEach {
            platform.granted.getOrPut(it) { mutableSetOf() } += PermissionNodes.MOD_REPORTS
        }
        runtime.permissions.load(quiet, profile(quiet).toBuilder().setReportNoticesOff(true).build())
        val change =
            CaseChanged
                .newBuilder()
                .setNumber(12)
                .setPlayerUuid(steve.toString())
                .setPlayerName("Steve")

        session.listener.caseChanged(change.build())
        platform.messages shouldBe emptyList()
        session.listener.caseChanged(change.setReported(CaseReported.newBuilder().setReason("Insults")).build())
        platform.messages.map { it.first } shouldContainExactly listOf(admin)
        platform.actions.map { it.command } shouldContainExactly listOf("/ogcloud reports take 12")

        // They did it themselves, so they have their own answer.
        change.metadataBuilder.actorBuilder.playerUuid = admin.toString()
        session.listener.caseChanged(change.build())
        platform.messages.map { it.first } shouldContainExactly listOf(admin)

        // Who gets a case is told, however they set the messages.
        val assigned = CaseAssigned.newBuilder().setPlayerUuid(quiet.toString())
        session.listener.caseChanged(change.setAssigned(assigned).build())
        platform.messages.map { it.first } shouldContainExactly listOf(admin, quiet)
    }

    @Test
    fun `reporters are told what became of it, and chat is passed on every second`() {
        val reasons =
            runtime.network.settings
                .toBuilder()
                .setVersion(2)
                .addReportReasons("Insults")
        session.listener.broadcast(NodeBroadcast.newBuilder().setNetworkSettings(reasons).build())
        val outcome =
            AdminOutcome
                .newBuilder()
                .setPlayerUuid(
                    steve.toString(),
                ).setSubjectName("Admin")
                .setReported(true)

        session.listener
            .deliver(Delivery.newBuilder().setAdminOutcome(outcome).build())
            .join()
            .success shouldBe true
        runtime.chat.said(OnlinePlayer(steve, "Steve", "b-1"), "Hi")
        scheduler.runAll()

        platform.messages.single().first shouldBe steve
        session.sent
            .filter { it.hasChat() }
            .flatMap { it.chat.linesList }
            .map { it.said.text } shouldContainExactly
            listOf("Hi")
    }

    private fun moderate() =
        session.listener.broadcast(NodeBroadcast.newBuilder().setNetworkSettings(moderationSettings(2)).build())

    /** Steve logged in with [profile]. */
    private fun playing(profile: PlayerProfile) {
        queries.login =
            ResolveLoginResponse
                .newBuilder()
                .setAllowed(true)
                .setProfile(profile)
                .build()
        runtime.login(steve, "Steve", address) { false }.join() shouldBe LoginDecision.Allowed
    }

    /** The read model says something else of Steve from now on. */
    private fun change(profile: PlayerProfile.Builder) {
        val held =
            runtime.permissions
                .rank(steve)
                ?.profile
                ?.version ?: 0
        queries.profiles[steve] = profile.setVersion(held + 1).build()
        val update = PlayerPermissionsUpdated.newBuilder().setPlayerUuid(steve.toString()).setVersion(held + 1)
        session.listener.broadcast(NodeBroadcast.newBuilder().setPlayerPermissions(update).build())
    }

    @Test
    fun `a login that never completes forgets its rank and its session`() {
        queries.login =
            ResolveLoginResponse
                .newBuilder()
                .setAllowed(true)
                .setProfile(profile(steve))
                .build()
        runtime.login(steve, "Steve", address) { false }.join()

        runtime.left(steve)

        runtime.permissions.rank(steve) shouldBe null
        // The controller opened a session for the login.
        session.sent
            .single()
            .playerActivity
            .hasDisconnected() shouldBe true
    }

    @Test
    fun `maintenance of this proxy's own group takes only logins with the bypass`() {
        queries.login =
            ResolveLoginResponse
                .newBuilder()
                .setAllowed(true)
                .setProfile(profile(steve))
                .build()
        session.listener.broadcast(maintenance("proxy"))

        runtime.login(steve, "Steve", address) { false }.join() shouldBe
            LoginDecision.Denied(messages.text(Message.KICK_GROUP_MAINTENANCE))
        // Only the rank, which comes with the login, says whether the player holds the bypass.
        runtime
            .login(steve, "Steve", address) { runtime.permissions.rank(steve) != null }
            .join() shouldBe LoginDecision.Allowed
    }

    @Test
    fun `a newer login elsewhere ends the player's connection here`() {
        val again = transfer { setReplacedLogin(ReplacedLogin.newBuilder().setPlayerUuid(steve.toString())) }

        session.listener
            .deliver(again)
            .join()
            .success shouldBe true
        platform.kicks shouldContainExactly listOf(steve to messages.text(Message.KICK_OTHER_LOGIN))

        platform.players.clear()
        session.listener
            .deliver(again)
            .join()
            .success shouldBe true
        platform.kicks.size shouldBe 1
    }

    @Test
    fun `with the permission system off, network maintenance asks the proxy's own permissions for the bypass`() {
        session.listener.broadcast(
            NodeBroadcast
                .newBuilder()
                .setNetworkSettings(
                    NetworkSettingsUpdated
                        .newBuilder()
                        .setVersion(2)
                        .setDefaultGroupId("lobby")
                        .setMaintenance(true)
                        .setMaintenanceKickMessage("<red>Maintenance")
                        .setPermissionSystemEnabled(false),
                ).build(),
        )
        queries.login =
            ResolveLoginResponse
                .newBuilder()
                .setAllowed(true)
                .setProfile(profile(steve))
                .build()

        denial(runtime.login(steve, "Steve", address) { false }.join()) shouldBe "§cMaintenance"
        runtime.login(steve, "Steve", address) { true }.join() shouldBe LoginDecision.Allowed
    }

    @Test
    fun `routing counts the network's players, so a backend other proxies filled takes nobody`() {
        session.listener.welcomed(
            Welcome
                .newBuilder()
                .setNetworkSettings(NetworkSettingsUpdated.newBuilder().setVersion(1).setDefaultGroupId("lobby"))
                .addServers(server("l-1", "lobby").toBuilder().setPlayers(50))
                .addServers(server("l-2", "lobby"))
                .build(),
        )

        runtime
            .initialServer(steve)
            .shouldBeInstanceOf<Route.To>()
            .backend.id shouldBe "l-2"

        queries.servers += server("l-1", "lobby")
        queries.servers += server("l-2", "lobby").toBuilder().setPlayers(50).build()
        scheduler.runAll()

        runtime
            .initialServer(steve)
            .shouldBeInstanceOf<Route.To>()
            .backend.id shouldBe "l-1"
    }

    @Test
    fun `a burst routed at once spreads over the group, counting players still on their way`() {
        welcomeLobby(maxPlayers = 2, "l-7", "l-8")
        val movers = List(4) { UUID.randomUUID().also { platform.players += OnlinePlayer(it, "m$it", "s-1") } }

        session.listener.deliver(transfer { setFromServerId("s-1").setGroupId("lobby") }).join()

        platform.connects.map { it.first } shouldContainExactlyInAnyOrder movers
        platform.connects.groupingBy { it.second }.eachCount() shouldBe mapOf("l-7" to 2, "l-8" to 2)
    }

    @Test
    fun `players on their way count for their backend until they arrive or the route expires`() {
        welcomeLobby(maxPlayers = 1, "l-7", "l-8")
        val (first, second, third) = List(3) { UUID.randomUUID() }

        runtime
            .initialServer(first)
            .shouldBeInstanceOf<Route.To>()
            .backend.id shouldBe "l-7"
        runtime
            .initialServer(second)
            .shouldBeInstanceOf<Route.To>()
            .backend.id shouldBe "l-8"
        runtime.initialServer(third) shouldBe Route.NoRoom

        // An arrived player counts once, as a player of the backend.
        platform.players += OnlinePlayer(first, "First", "l-7")
        runtime.initialServer(third) shouldBe Route.NoRoom

        // A route that never arrived, say a refused connection, stops counting.
        clock.advance(Duration.ofSeconds(60))
        runtime
            .initialServer(third)
            .shouldBeInstanceOf<Route.To>()
            .backend.id shouldBe "l-8"
    }

    // Velocity routes logins on several threads at once; each must see the routes decided before it (D-0176).
    @Test
    @Timeout(10)
    fun `logins routed at the same moment see each other on their way`() {
        welcomeLobby(maxPlayers = 1, "l-7", "l-8")
        val first = UUID.randomUUID()
        val routes = ConcurrentLinkedQueue<Route>()
        val second = Thread { routes += runtime.initialServer(UUID.randomUUID()) }
        val firstChecking = CountDownLatch(1)
        val secondChecked = AtomicBoolean()
        // The first login has read the counts and is checking its permissions: until the second has done the same,
        // or waits for the first to finish.
        platform.permissionChecked = { player ->
            if (player == first) {
                firstChecking.countDown()
                while (!secondChecked.get() && second.state !in setOf(Thread.State.BLOCKED, Thread.State.WAITING)) {
                    Thread.onSpinWait()
                }
            } else {
                secondChecked.set(true)
            }
        }
        val firstThread = Thread { routes += runtime.initialServer(first) }

        firstThread.start()
        firstChecking.await()
        second.start()
        firstThread.join()
        second.join()

        routes.map { it.shouldBeInstanceOf<Route.To>().backend.id } shouldContainExactlyInAnyOrder listOf("l-7", "l-8")
    }

    @Test
    fun `a player a backend turned away mid-switch goes to another backend of its group`() {
        welcomeLobby(maxPlayers = 10, "l-7", "l-8")
        val player = UUID.randomUUID()

        runtime
            .refused(player, "l-7")
            .shouldBeInstanceOf<Route.To>()
            .backend.id shouldBe "l-8"
    }

    @Test
    fun `a player whom a whole group turned away mid-switch goes to the default group`() {
        val backend = { route: Route -> route.shouldBeInstanceOf<Route.To>().backend.id }

        backend(runtime.refused(steve, "b-1")) shouldBe "l-1"
        backend(runtime.refused(steve, "gone")) shouldBe "l-1"
        runtime.refused(steve, "l-1") shouldBe Route.NoRoom
    }

    // An empty server that is stopping has the fewest players, so the usual pick would be the same one again.
    @Test
    fun `a joining player whose backend failed goes to another one, which others may still use`() {
        welcomeLobby(maxPlayers = 10, "l-7", "l-8")
        platform.players += OnlinePlayer(UUID.randomUUID(), "First", "l-8")
        val player = UUID.randomUUID()
        val backend = { route: Route -> route.shouldBeInstanceOf<Route.To>().backend.id }

        backend(runtime.initialServer(player)) shouldBe "l-7"
        backend(runtime.failed(player, "l-7")) shouldBe "l-8"
        // One player's broken connection must not close the server to everyone.
        backend(runtime.initialServer(UUID.randomUUID())) shouldBe "l-7"
    }

    // Dead servers look empty, so without remembering them a player bounces between two of them while a third has room.
    @Test
    fun `a player whose servers die one after another tries each once, then hears that there is none`() {
        welcomeLobby(maxPlayers = 10, "l-7", "l-8", "l-9")
        platform.players += OnlinePlayer(UUID.randomUUID(), "Settled", "l-9")
        val player = UUID.randomUUID()
        val backend = { route: Route -> route.shouldBeInstanceOf<Route.To>().backend.id }

        val second = backend(runtime.failed(player, "l-7"))
        second shouldBe "l-8"
        // Each connection may take seconds to fail, so the first one is not forgotten while they go on failing.
        clock.advance(Duration.ofSeconds(10))
        backend(runtime.failed(player, second)) shouldBe "l-9"
        clock.advance(Duration.ofSeconds(10))
        runtime.failed(player, "l-9") shouldBe Route.NoRoom

        clock.advance(Duration.ofSeconds(16))
        backend(runtime.failed(player, "l-7")) shouldBe "l-8"
    }

    // Its heartbeat may still show room; trying it again would only bounce players off it.
    @Test
    fun `a backend that turned a player away counts as full for a while`() {
        welcomeLobby(maxPlayers = 10, "l-7", "l-8", "l-9")
        runtime.refused(UUID.randomUUID(), "l-7")
        runtime.refused(UUID.randomUUID(), "l-8")

        runtime
            .initialServer(UUID.randomUUID())
            .shouldBeInstanceOf<Route.To>()
            .backend.id shouldBe "l-9"
        clock.advance(Duration.ofSeconds(60))
        runtime
            .initialServer(UUID.randomUUID())
            .shouldBeInstanceOf<Route.To>()
            .backend.id shouldBe "l-7"
    }

    @Test
    fun `a transfer without room leaves the players where they are, tells them and reports it`() {
        welcomeLobby(maxPlayers = 1, "l-7")
        platform.players += OnlinePlayer(UUID.randomUUID(), "Sitting", "l-7")
        platform.connects.clear()

        val outcome = session.listener.deliver(transfer { setPlayerUuid(steve.toString()).setGroupId("lobby") }).join()

        outcome.let { it.success to it.message } shouldBe (false to "1 of 1 players had no room")
        platform.connects shouldBe emptyList()
        platform.kicks shouldBe emptyList()
        platform.messages.last() shouldBe (steve to messages.text(Message.SWITCH_NO_ROOM))
    }

    @Test
    fun `the hub command brings a player to the default group, or says why they stay`() {
        val said = { platform.messages.last() }

        runtime.toDefaultGroup(steve)
        platform.connects shouldContainExactly listOf(steve to "l-1")
        platform.messages shouldBe emptyList()

        runtime.toDefaultGroup(admin)
        said() shouldBe (admin to messages.text(Message.HUB_THERE))

        session.listener.broadcast(maintenance("lobby"))
        runtime.toDefaultGroup(steve)
        said() shouldBe (steve to messages.text(Message.SWITCH_GROUP_MAINTENANCE))
        platform.connects.size shouldBe 1

        // Somebody who left while they typed it.
        runtime.toDefaultGroup(UUID.randomUUID())
        platform.messages.count { it.first !in setOf(steve, admin) } shouldBe 0
    }

    @Test
    fun `a player between two servers is not disconnected by a move without room, nor counted where they did not go`() {
        welcomeLobby(maxPlayers = 1, "l-7")
        platform.players += OnlinePlayer(UUID.randomUUID(), "Sitting", "l-7")
        val alex = UUID.randomUUID()
        platform.players += OnlinePlayer(alex, "Alex", null)

        session.listener
            .deliver(transfer { setPlayerUuid(alex.toString()).setGroupId("lobby") })
            .join()
            .message shouldBe "1 of 1 players had no room"
        platform.kicks shouldBe emptyList()

        platform.players.removeIf { it.name == "Sitting" }
        platform.switching += alex
        session.listener
            .deliver(transfer { setPlayerUuid(alex.toString()).setGroupId("lobby") })
            .join()
            .message shouldBe "1 of 1 players did not get there"
        runtime.initialServer(UUID.randomUUID()).shouldBeInstanceOf<Route.To>()
    }

    @Test
    fun `players this proxy moved away free their backend at once, before the heartbeats show it`() {
        val leaving = List(2) { OnlinePlayer(UUID.randomUUID(), "leaver$it", "l-7") }
        platform.players += leaving
        // The heartbeats counted both, all of them this proxy's.
        welcomeLobby(maxPlayers = 2, "l-7", players = 2)
        platform.players -= leaving.toSet()
        platform.players += leaving.map { it.copy(serverId = "b-1") }

        runtime
            .initialServer(UUID.randomUUID())
            .shouldBeInstanceOf<Route.To>()
            .backend.id shouldBe "l-7"
    }

    @Test
    fun `a lobby this proxy's players just left takes a joining player, though its heartbeat still counts them`() {
        lobbyThatOnlyLooksFull()

        val joining = UUID.randomUUID()
        val backend = { route: Route -> route.shouldBeInstanceOf<Route.To>().backend.id }
        backend(runtime.initialServer(joining)) shouldBe "l-7"
        // So does a player whose own server went down, while a transfer without room still moves nobody.
        backend(runtime.failed(UUID.randomUUID(), "b-1")) shouldBe "l-7"
        runtime.route(UUID.randomUUID(), Destination.Group("lobby")) shouldBe Route.NoRoom
        // A lobby other proxies really filled refuses the player, who then hears it; the next one hears it at once.
        runtime.refused(joining, "l-7") shouldBe Route.NoRoom
        runtime.initialServer(UUID.randomUUID()) shouldBe Route.NoRoom
    }

    @Test
    fun `a group that closes sends its players to a lobby that only looks full`() {
        lobbyThatOnlyLooksFull()

        session.listener.broadcast(maintenance("bedwars"))

        platform.connects shouldContainExactly listOf(steve to "l-7")
        platform.kicks shouldBe emptyList()
    }

    /** Two players of this proxy's just left l-7, which holds two. */
    private fun lobbyThatOnlyLooksFull() {
        val leaving = List(2) { OnlinePlayer(UUID.randomUUID(), "leaver$it", "l-7") }
        platform.players += leaving
        welcomeLobby(maxPlayers = 2, "l-7", players = 2)
        platform.players -= leaving.toSet()
        // The next refresh comes before the lobby's next heartbeat.
        queries.servers +=
            server("l-7", "lobby")
                .toBuilder()
                .setMaxPlayers(2)
                .setPlayers(2)
                .build()
        scheduler.runAll()
    }

    private fun welcomeLobby(
        maxPlayers: Int,
        vararg ids: String,
        players: Int = 0,
    ) {
        val welcome =
            Welcome
                .newBuilder()
                .setNetworkSettings(NetworkSettingsUpdated.newBuilder().setVersion(1).setDefaultGroupId("lobby"))
                .addServers(server("b-1", "bedwars"))
                .addServers(server("s-1", "source"))
                .addAllServers(
                    ids.map {
                        server(it, "lobby")
                            .toBuilder()
                            .setMaxPlayers(maxPlayers)
                            .setPlayers(players)
                            .build()
                    },
                ).build()
        // The first Welcome's lobby is gone once two lists in a row miss it.
        repeat(2) { session.listener.welcomed(welcome) }
    }

    @Test
    fun `a transfer to a named server goes there, unless its group is in maintenance`() {
        val toBedwars = transfer { setPlayerUuid(admin.toString()).setServerId("b-1") }
        val toNowhere = transfer { setPlayerUuid(admin.toString()).setServerId("gone") }
        val steveToBedwars = transfer { setPlayerUuid(steve.toString()).setServerId("b-1") }

        session.listener
            .deliver(toBedwars)
            .join()
            .success shouldBe true
        session.listener
            .deliver(toNowhere)
            .join()
            .let { it.success to it.message } shouldBe (false to "unknown server")
        session.listener.broadcast(maintenance("bedwars"))
        platform.connects.clear()
        session.listener
            .deliver(steveToBedwars)
            .join()
            .success shouldBe false

        platform.connects shouldBe emptyList()
        platform.messages.last() shouldBe (steve to messages.text(Message.SWITCH_GROUP_MAINTENANCE))
        runtime.mayEnter(steve, "b-1") shouldBe false
        runtime.mayEnter(admin, "b-1") shouldBe true
        runtime.mayEnter(steve, "l-1") shouldBe true
    }

    @Test
    fun `a full proxy turns players away before asking anyone, but not one who logs in again`() {
        repeat(MAX_PLAYERS - 2) { platform.players += OnlinePlayer(UUID.randomUUID(), "p$it", null) }

        runtime.login(UUID.randomUUID(), "Late", address) { false }.join() shouldBe
            LoginDecision.Denied(messages.text(Message.KICK_PROXY_FULL))
        runtime.login(steve, "Steve", address) { false }.join() shouldBe
            LoginDecision.Denied(messages.text(Message.KICK_LOGIN_FAILED))
    }

    /** [admin] is one of the team, whom the version [hidden] of their profile hid; null for one who shows. */
    private fun team(hidden: Long?) {
        val nodes = listOf(PermissionNodes.MOD_VANISH)
        queries.permissionGroups["team"] =
            PermissionGroup
                .newBuilder()
                .setPermissionGroupId("team")
                .addAllPermissions(nodes)
                .build()
        val profile = profile(admin).toBuilder().setPermissionGroupId("team").setHidden(hidden != null)
        runtime.permissions.load(admin, profile.setVersion(hidden ?: 1).build()).join()
    }

    @Test
    fun `hidden moderators take no place and count nowhere, but the network knows where they are`() {
        team(hidden = 3)
        repeat(MAX_PLAYERS - 2) { platform.players += OnlinePlayer(UUID.randomUUID(), "p$it", null) }
        scheduler.runAll()

        runtime.networkPlayers shouldBe MAX_PLAYERS - 1
        session.sent
            .first { it.hasHeartbeat() }
            .heartbeat.players shouldBe MAX_PLAYERS - 1
        session.sent
            .first { it.hasPlayerSnapshot() }
            .playerSnapshot.playersCount shouldBe MAX_PLAYERS
        // The place the moderator does not take is still free.
        runtime.login(UUID.randomUUID(), "Late", address) { false }.join() shouldBe
            LoginDecision.Denied(messages.text(Message.KICK_LOGIN_FAILED))
        runtime.reports.complete(RecordingSender(player = steve), listOf("A")) shouldBe emptyList()
        runtime.reports.complete(RecordingSender(player = admin), listOf("A")) shouldContainExactly listOf("Admin")
    }

    @Test
    fun `a moderator is brought beside a player at once, hidden and also onto a full server`() {
        team(hidden = null)
        repeat(50) { platform.players += OnlinePlayer(UUID.randomUUID(), "b$it", "b-1") }
        runtime.hiddenLogin(admin, "b-1") shouldBe null
        var told: HiddenLogin? = null
        platform.connecting = { told = runtime.hiddenLogin(admin, "b-1") }

        val arrival = HiddenArrival.newBuilder().setBesidePlayerUuid(steve.toString()).setProfileVersion(4)
        val request =
            transfer {
                setPlayerUuid(admin.toString())
                setServerId("b-1")
                setHiddenArrival(arrival)
            }
        session.listener
            .deliver(request)
            .join()
            .success shouldBe true

        platform.connects shouldContainExactly listOf(admin to "b-1")
        // The server learns whom to stand beside from this one connect, later ones only that they hide.
        told shouldBe HiddenLogin(4, steve)
        runtime.hiddenLogin(admin, "b-1") shouldBe HiddenLogin(4)

        platform.switching += admin
        session.listener
            .deliver(request)
            .join()
            .success shouldBe false
        platform.messages.last() shouldBe (admin to messages.text(Message.CASE_JOIN_FAILED))
    }

    @Test
    fun `the network's players are the other proxies' and this one's own, counted live`() {
        fun proxy(
            id: String,
            players: Int,
        ) = server(id, "proxy")
            .toBuilder()
            .setGroupType(GroupType.GROUP_TYPE_PROXY)
            .setPlayers(players)
            .build()
        queries.servers += listOf(proxy("p-1", 7), proxy("p-2", 30), server("l-1", "lobby"), server("b-1", "bedwars"))

        scheduler.runAll()

        runtime.networkPlayers shouldBe 32
    }

    @Test
    fun `players are reported as they join, switch and leave`() {
        runtime.joined(steve, "Steve")
        runtime.isMoving(steve) shouldBe false
        runtime.switched(steve, null, "l-1")
        runtime.isMoving(steve) shouldBe true
        runtime.left(steve)
        runtime.isMoving(steve) shouldBe false

        session.sent.map { it.playerActivity.activityCase.name } shouldContainExactly
            listOf("CONNECTED", "SWITCHED", "DISCONNECTED")
        runtime
            .initialServer(steve)
            .shouldBeInstanceOf<Route.To>()
            .backend.id shouldBe "l-1"
    }

    @Test
    fun `a proxy kicks any player in the network (D-0208)`() {
        val elsewhere = UUID.randomUUID()

        runtime.api.kickPlayer(elsewhere, "<red>Banned").join()

        session.sent.last().transfer.let {
            it.playerUuid shouldBe elsewhere.toString()
            it.kickMessage shouldBe "<red>Banned"
        }
    }

    @Test
    fun `a draining proxy's own players are kicked with the catalog's shutdown text`() {
        // Players on their way to a backend have none yet; they leave with the rest.
        platform.players += OnlinePlayer(UUID.randomUUID(), "Alex", null)

        session.listener
            .deliver(transfer { setFromServerId("p-1").setKickMessage("") })
            .join()
            .success shouldBe true

        platform.kicks.map { it.first } shouldContainExactlyInAnyOrder platform.players.map { it.uuid }
        platform.kicks.map { it.second }.toSet() shouldBe setOf(messages.text(Message.KICK_SHUTDOWN))
    }

    @Test
    fun `transfers route each player, and a gone player fails the delivery`() {
        val toLobby = transfer { setPlayerUuid(steve.toString()).setGroupId("lobby") }
        val everyone = transfer { setFromServerId("l-1").setKickMessage("<red>Bye") }
        val ghost = transfer { setPlayerUuid(UUID.randomUUID().toString()).setGroupId("lobby") }

        session.listener
            .deliver(toLobby)
            .join()
            .success shouldBe true
        session.listener
            .deliver(everyone)
            .join()
            .success shouldBe true
        session.listener
            .deliver(ghost)
            .join()
            .success shouldBe false
        platform.connects shouldContainExactly listOf(steve to "l-1")
        platform.kicks.map { it.first to it.second.toLegacy() } shouldContainExactly listOf(admin to "§cBye")
    }

    @Test
    fun `link codes reach the player on this proxy`() {
        val code =
            Delivery
                .newBuilder()
                .setLinkCode(
                    LinkCodeIssued.newBuilder().setPlayerUuid(steve.toString()).setCode("123456"),
                ).build()

        session.listener
            .deliver(code)
            .join()
            .success shouldBe true
        platform.messages.single().second shouldBe messages.text(Message.LINK_CODE, "code" to "123456")
    }

    @Test
    fun `network maintenance kicks players without the bypass and tells admins`() {
        session.listener.broadcast(
            NodeBroadcast
                .newBuilder()
                .setNetworkSettings(
                    NetworkSettingsUpdated
                        .newBuilder()
                        .setVersion(2)
                        .setDefaultGroupId("lobby")
                        .setMaintenance(true)
                        .setMaintenanceKickMessage("<red>Maintenance"),
                ).build(),
        )

        platform.kicks.map { it.first to it.second.toLegacy() } shouldContainExactly listOf(steve to "§cMaintenance")
        platform.messages.map { it.first } shouldContainExactly listOf(admin)
    }

    @Test
    fun `maintenance that began during a login turns the player away once they are in`() {
        session.listener.broadcast(maintenance("proxy"))
        platform.kicks.clear()

        runtime.joined(admin, "Admin")
        runtime.joined(steve, "Steve")

        platform.kicks shouldContainExactly listOf(steve to messages.text(Message.KICK_GROUP_MAINTENANCE))
    }

    @Test
    fun `a player who was on their way into a group as it closed is sent on when they arrive`() {
        val alex = UUID.randomUUID()
        platform.players += OnlinePlayer(alex, "Alex", null)
        session.listener.broadcast(maintenance("bedwars"))
        platform.connects.clear()

        runtime.arrived(admin, "b-1")
        runtime.arrived(alex, "b-1")

        platform.connects shouldContainExactly listOf(alex to "l-1")
    }

    @Test
    fun `the proxy learns its own name from the gateway's lists`() {
        runtime.displayName shouldBe "p-1"

        queries.servers += server("p-1", "proxy")
        scheduler.runAll()

        runtime.displayName shouldBe "proxy-p-1"
    }

    @Test
    fun `group maintenance moves players without the bypass to the default group`() {
        session.listener.broadcast(maintenance("bedwars"))

        platform.connects shouldContainExactly listOf(steve to "l-1")
        platform.messages.single().second shouldBe
            messages.text(
                Message.NOTIFY_GROUP_MAINTENANCE,
                "group" to "bedwars",
                "status" to messages.text(Message.STATUS_ENABLED),
            )
    }

    @Test
    fun `maintenance of this proxy's own group kicks players without the bypass`() {
        session.listener.broadcast(maintenance("proxy"))

        platform.kicks shouldContainExactly listOf(steve to messages.text(Message.KICK_GROUP_MAINTENANCE))
    }

    @Test
    fun `a new Welcome replaces group flags learned before it and asks the gateway for every group`() {
        session.listener.broadcast(maintenance("bedwars"))
        queries.groups +=
            GroupInfo
                .newBuilder()
                .setGroupId("arena")
                .setGroupType(GroupType.GROUP_TYPE_DYNAMIC)
                .setMaintenance(true)
                .build()

        // While the proxy was away, bedwars left maintenance and arena, without servers yet, entered it.
        session.listener.welcomed(
            Welcome
                .newBuilder()
                .setNetworkSettings(NetworkSettingsUpdated.newBuilder().setVersion(1).setDefaultGroupId("lobby"))
                .addServers(server("b-1", "bedwars"))
                .build(),
        )

        runtime.network.inMaintenance("bedwars") shouldBe false
        runtime.network.inMaintenance("arena") shouldBe true
    }

    @Test
    fun `a group that closed while the proxy was away is emptied once`() {
        val closed = server("b-1", "bedwars").toBuilder().setGroupMaintenance(true)
        val welcome =
            Welcome
                .newBuilder()
                .setNetworkSettings(NetworkSettingsUpdated.newBuilder().setVersion(1).setDefaultGroupId("lobby"))
                .addServers(server("l-1", "lobby"))
                .addServers(closed)
                .build()
        repeat(2) { session.listener.welcomed(welcome) }

        platform.connects shouldContainExactly listOf(steve to "l-1")
        platform.messages.map { it.first } shouldContainExactly listOf(admin)
    }

    @Test
    fun `ranks held before a reconnect are loaded again, as broadcasts may have been missed`() {
        queries.login =
            ResolveLoginResponse
                .newBuilder()
                .setAllowed(true)
                .setProfile(profile(steve))
                .build()
        runtime.login(steve, "Steve", address) { false }.join()
        queries.permissionGroups["vip"] = PermissionGroup.newBuilder().setPermissionGroupId("vip").build()
        queries.profiles[steve] =
            profile(steve)
                .toBuilder()
                .setPermissionGroupId("vip")
                .setVersion(2)
                .build()

        session.listener.welcomed(
            Welcome.newBuilder().setNetworkSettings(NetworkSettingsUpdated.newBuilder().setVersion(1)).build(),
        )

        runtime.permissions
            .rank(steve)
            ?.group
            ?.permissionGroupId shouldBe "vip"
        platform.rankChanges.flatten() shouldContain steve
    }

    @Test
    fun `a proxy that missed lifecycle events learns of them with the next refreshes`() {
        // Meanwhile l-1 stopped and l-2 started, and neither event arrived.
        queries.servers += server("l-2", "lobby")
        queries.servers += server("b-1", "bedwars")
        // A server missing once may only have lost its record for a moment.
        repeat(2) { scheduler.runAll() }

        platform.registered shouldContainExactlyInAnyOrder listOf("b-1", "l-2")
        runtime
            .initialServer(steve)
            .shouldBeInstanceOf<Route.To>()
            .backend.id shouldBe "l-2"
    }

    @Test
    fun `lifecycle events update the directory and tell admins`() {
        session.listener.lifecycle(
            ServerLifecycleChanged
                .newBuilder()
                .setServerId("b-1")
                .setDisplayName("bedwars-b-1")
                .setGroupId("bedwars")
                .setState(ServerState.SERVER_STATE_STOPPING)
                .build(),
        )

        platform.registered shouldContainExactly listOf("l-1")
        platform.messages.single().second shouldBe
            messages.text(Message.NOTIFY_SERVER, "server" to "bedwars-b-1", "state" to "STOPPING", "group" to "bedwars")
    }

    private fun maintenance(group: String) =
        NodeBroadcast
            .newBuilder()
            .setGroup(
                GroupUpdated
                    .newBuilder()
                    .setVersion(5)
                    .setGroupId(group)
                    .setGroupType(GroupType.GROUP_TYPE_DYNAMIC)
                    .setMaintenance(true),
            ).build()

    private fun transfer(request: TransferRequested.Builder.() -> Unit) =
        Delivery.newBuilder().setTransfer(TransferRequested.newBuilder().apply(request)).build()

    private fun profile(player: UUID) =
        PlayerProfile
            .newBuilder()
            .setPlayerUuid(player.toString())
            .setPlayerName("Steve")
            .setPermissionGroupId("default")
            .build()

    private fun denial(decision: LoginDecision): String = (decision as LoginDecision.Denied).message.toLegacy()

    private companion object {
        const val MAX_PLAYERS = 10
    }
}
