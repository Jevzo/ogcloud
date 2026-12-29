package io.ogwars.cloud.controller.consume

import io.ogwars.cloud.contracts.events.v1.GameState
import io.ogwars.cloud.contracts.events.v1.SaidLine
import io.ogwars.cloud.contracts.toTimestamp
import io.ogwars.cloud.controller.TestValkey
import io.ogwars.cloud.controller.lifecycle.LifecycleFixture
import io.ogwars.cloud.controller.readmodel.InMemoryPlayerStore
import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.permission.PlayerRank
import io.ogwars.cloud.domain.server.ServerState
import io.ogwars.cloud.domain.server.ServerVitals
import io.ogwars.cloud.domain.server.TransferTarget
import io.ogwars.cloud.domain.session.PlayerSession
import io.ogwars.cloud.livestate.ValkeyChatMemory
import io.ogwars.cloud.livestate.ValkeySessionStore
import io.ogwars.cloud.messaging.NonRetryableEventException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID
import io.ogwars.cloud.domain.server.GameState as DomainGameState

class ConsumerHandlersTest {
    private val lobby = group(id = "lobby")
    private val bedwars = group(id = "bedwars")
    private val smp = group(GroupType.STATIC, id = "smp")
    private val f = LifecycleFixture(listOf(lobby, bedwars, smp))
    private val events = Events(f.clock)
    private val sessions = ValkeySessionStore(TestValkey.connection)
    private val commands = ServerCommandHandler(f.lifecycle, f.groupStore, f.servers)
    private val heartbeats = HeartbeatHandler(f.lifecycle)
    private val gameStates = GameStateHandler(f.lifecycle)
    private val activity = PlayerActivityHandler(sessions, f.events)
    private val memory = ValkeyChatMemory(TestValkey.connection)
    private val players = InMemoryPlayerStore()
    private val chat = ChatSaidHandler(f.servers, players, memory, f.clock)

    @Test
    fun `a request creates the server under the requested id`() {
        val id = UUID.randomUUID()

        commands.handle(events.request(id, "bedwars"))
        commands.handle(events.request(id, "bedwars"))

        f.state(id) shouldBe ServerState.REQUESTED
        f.events.transitions.size shouldBe 1
    }

    @Test
    fun `a plugin gets no server beyond the group's maximum, an admin does (D-0295)`() {
        val ids = List(bedwars.scaling.maxInstances + 1) { UUID.randomUUID() }

        ids.forEach { commands.handle(events.request(it, "bedwars", events.plugin)) }

        ids.map(f::state) shouldContainExactly
            List(bedwars.scaling.maxInstances) { ServerState.REQUESTED } + null

        commands.handle(events.request(ids.last(), "bedwars"))
        f.state(ids.last()) shouldBe ServerState.REQUESTED
    }

    @Test
    fun `malformed or unknown commands are not retried`() {
        shouldThrow<NonRetryableEventException> { commands.handle(events.request(UUID.randomUUID(), "ghost")) }
        shouldThrow<NonRetryableEventException> { commands.handle(events.request(UUID.randomUUID(), "Bad_Group")) }
        shouldThrow<NonRetryableEventException> {
            commands.handle(
                events
                    .request(UUID.randomUUID(), "bedwars")
                    .toBuilder()
                    .setServerId("x")
                    .build(),
            )
        }
    }

    @Test
    fun `template pushes are left to the gateway`() {
        val id = UUID.randomUUID()
        commands.handle(events.request(id, "bedwars"))

        commands.handle(events.push(id))

        f.state(id) shouldBe ServerState.REQUESTED
    }

    @Test
    fun `a STATIC group never gets a second server`() {
        val first = UUID.randomUUID()
        commands.handle(events.request(first, "smp"))

        commands.handle(events.request(UUID.randomUUID(), "smp"))

        f.servers.listByGroup(smp.id).map { it.value.id } shouldContainExactly listOf(first)
    }

    @Test
    fun `stop and kill reach the lifecycle with the admin as actor`() {
        val stopped = running(bedwars, players = 0)
        val killed = running(bedwars, players = 0)

        commands.handle(events.stop(stopped))
        commands.handle(events.kill(killed))

        f.state(stopped) shouldBe ServerState.STOPPING
        f.pods.deleted.map { it.second } shouldContainExactly listOf(null, Duration.ofSeconds(1))
    }

    @Test
    fun `the first heartbeat makes a server RUNNING and old ones do not roll counts back`() {
        val id = starting(bedwars)
        val late = events.heartbeat(id, players = 9)
        f.clock.advance(Duration.ofSeconds(5))

        heartbeats.handle(events.heartbeat(id, players = 4))
        heartbeats.handle(late)

        f.servers
            .get(id)
            ?.value
            ?.state shouldBe ServerState.RUNNING
        f.servers
            .get(id)
            ?.value
            ?.players shouldBe 4
    }

    @Test
    fun `a server's record holds the vitals of its last heartbeat (D-0355)`() {
        val id = running(bedwars, players = 0)

        heartbeats.handle(
            events.heartbeat(id, players = 0) {
                setTps(19.9).setMspt(12.5).setMemoryUsedBytes(512).setMemoryMaxBytes(1_024)
            },
        )
        f.server(id).vitals shouldBe ServerVitals(19.9, 12.5, 512, 1_024)

        // Folia without players has measured no tick.
        heartbeats.handle(
            events.heartbeat(id, players = 0) {
                setTps(20.0).setMspt(0.0).setMemoryUsedBytes(512).setMemoryMaxBytes(1_024)
            },
        )
        f.server(id).vitals shouldBe ServerVitals(20.0, null, 512, 1_024)

        // A proxy sends no ticks, and what no server can have is left out.
        heartbeats.handle(events.heartbeat(id, players = 0) { setMemoryUsedBytes(512).setMemoryMaxBytes(1_024) })
        f.server(id).vitals shouldBe ServerVitals(null, null, 512, 1_024)
        heartbeats.handle(events.heartbeat(id, players = 7) { setTps(Double.NaN).setMemoryMaxBytes(1_024) })
        f.server(id).vitals shouldBe null
        f.server(id).players shouldBe 7
    }

    @Test
    fun `game states update, and ENDING sends players to the default group and drains`() {
        val id = running(bedwars, players = 6)

        gameStates.handle(events.gameState(id, GameState.GAME_STATE_INGAME))
        f.servers
            .get(id)
            ?.value
            ?.gameState shouldBe DomainGameState.INGAME
        gameStates.handle(events.gameState(id, GameState.GAME_STATE_ENDING))

        f.events.transfers shouldContainExactly listOf(id to TransferTarget.ToGroup(GroupId("lobby")))
        f.state(id) shouldBe ServerState.DRAINING
    }

    @Test
    fun `a game that began before the first heartbeat is no lobby`() {
        val id = starting(bedwars)

        gameStates.handle(events.gameState(id, GameState.GAME_STATE_INGAME))
        heartbeats.handle(events.heartbeat(id, players = 8))

        f.server(id).gameState shouldBe DomainGameState.INGAME
        f.state(id) shouldBe ServerState.RUNNING
    }

    @Test
    fun `heartbeats repair a lost game state, ENDING included (D-0326)`() {
        val id = running(bedwars, players = 6)

        heartbeats.handle(events.heartbeat(id, players = 6, GameState.GAME_STATE_INGAME))
        f.server(id).gameState shouldBe DomainGameState.INGAME

        repeat(2) { heartbeats.handle(events.heartbeat(id, players = 6, GameState.GAME_STATE_ENDING)) }
        f.events.transfers shouldContainExactly listOf(id to TransferTarget.ToGroup(GroupId("lobby")))
        f.state(id) shouldBe ServerState.DRAINING
    }

    @Test
    fun `a report from before the known game state changes nothing`() {
        val id = running(bedwars, players = 6)
        val early = events.heartbeat(id, players = 6, GameState.GAME_STATE_LOBBY)
        val ending = events.gameState(id, GameState.GAME_STATE_ENDING)
        f.clock.advance(Duration.ofSeconds(1))
        gameStates.handle(events.gameState(id, GameState.GAME_STATE_INGAME))

        heartbeats.handle(early)
        gameStates.handle(ending)

        f.server(id).gameState shouldBe DomainGameState.INGAME
        f.state(id) shouldBe ServerState.RUNNING
        f.events.transfers shouldBe emptyList()
    }

    @Test
    fun `a game that ends on a draining server sends its players away`() {
        val id = running(bedwars, players = 6)
        commands.handle(events.stop(id))

        gameStates.handle(events.gameState(id, GameState.GAME_STATE_ENDING))

        f.events.transfers shouldContainExactly listOf(id to TransferTarget.ToGroup(GroupId("lobby")))
        f.state(id) shouldBe ServerState.DRAINING
    }

    @Test
    fun `an ENDING whose first try failed sends the players away on redelivery, but only until it drains`() {
        val id = running(bedwars, players = 6)
        val current = f.servers.get(id) ?: error("missing")
        f.servers.compareAndSet(current.revision, current.value.copy(gameState = DomainGameState.ENDING))

        repeat(2) { gameStates.handle(events.gameState(id, GameState.GAME_STATE_ENDING)) }

        f.state(id) shouldBe ServerState.DRAINING
        f.events.transfers shouldContainExactly listOf(id to TransferTarget.ToGroup(GroupId("lobby")))
    }

    @Test
    fun `only the proxy that holds a session moves and ends it`() {
        val player = UUID.randomUUID()
        val proxy = UUID.randomUUID()
        val backend = UUID.randomUUID()
        sessions.put(PlayerSession(player, "Steve", proxy, null, "default", 0, f.clock.instant()))

        activity.handle(events.switched(player, proxy, backend))
        sessions.get(player)?.value?.serverId shouldBe backend
        sessions.get(player)?.value?.serverSince shouldBe f.clock.instant()
        activity.handle(events.switched(player, UUID.randomUUID(), UUID.randomUUID()))
        sessions.get(player)?.value?.serverId shouldBe backend

        activity.handle(events.disconnected(player, UUID.randomUUID()))
        sessions.get(player)?.value?.proxyId shouldBe proxy
        activity.handle(events.disconnected(player, proxy))
        sessions.get(player) shouldBe null
    }

    @Test
    fun `an older connection that ends late leaves the new session on the same proxy`() {
        val player = UUID.randomUUID()
        val proxy = UUID.randomUUID()
        val late = events.disconnected(player, proxy)
        f.clock.advance(Duration.ofSeconds(2))
        sessions.put(PlayerSession(player, "Steve", proxy, null, "default", 0, f.clock.instant()))

        activity.handle(late)

        sessions.get(player)?.value?.proxyId shouldBe proxy
    }

    @Test
    fun `what players write is remembered once, under the server's name and not later than now`() {
        val server = running(bedwars, players = 2)
        val (steve, rita) = List(2) { UUID.randomUUID() }
        val names = listOf(steve, rita).map { "P${it.toString().take(8)}" }
        val now = f.clock.instant()

        fun line(
            text: String,
            saidAt: Instant,
        ) = SaidLine
            .newBuilder()
            .setPlayerUuid(steve.toString())
            .setPlayerName(names[0])
            .setText(text)
            .setSaidAt(saidAt.toTimestamp())
        val early = line("Hi", now.minusSeconds(1))
        val ahead = line("Bye", now.plus(Duration.ofHours(1)))
        val whisper = line("Psst", now).setRecipientName(names[1])

        val said = events.chat(server, early, ahead, whisper)
        repeat(2) { chat.handle(said) }

        val public = memory.aroundPlayer(steve, current = null, now)
        public.map { it.text to it.saidAt } shouldContainExactly listOf("Hi" to now.minusSeconds(1), "Bye" to now)
        public.first().serverName shouldBe
            f.servers
                .get(server)
                ?.value
                ?.displayName
        memory.between(names[1], names[0], now).map { it.recipientName }.toSet() shouldBe setOf(names[1])
    }

    @Test
    fun `a private message to an id goes to whose it is, and one to nobody's is forgotten`() {
        val server = running(bedwars, players = 2)
        val now = f.clock.instant()
        val (steve, rita) = List(2) { UUID.randomUUID() }
        val names = listOf(steve, rita).map { "P${it.toString().take(8)}" }
        players.recordSeen(rita, names[1], now, PlayerRank(rita, "default", null))

        fun line(
            text: String,
            to: UUID,
        ) = SaidLine
            .newBuilder()
            .setPlayerUuid(steve.toString())
            .setPlayerName(names[0])
            .setRecipientUuid(to.toString())
            .setText(text)
            .setSaidAt(now.toTimestamp())

        chat.handle(events.chat(server, line("You noob", rita), line("Anybody?", UUID.randomUUID())))

        memory.between(names[1], names[0], now).map { it.text } shouldContainExactly listOf("You noob")
        memory.aroundPlayer(steve, current = null, now).map { it.text } shouldBe emptyList()
    }

    @Test
    fun `an answer that names nobody goes to the only one its writer wrote with, or is forgotten`() {
        val server = running(bedwars, players = 3)
        val now = f.clock.instant()
        val suffix = UUID.randomUUID().toString().take(8)
        val (steve, rita, alex) = listOf("S$suffix", "R$suffix", "A$suffix")

        fun line(
            by: String,
            text: String,
        ) = SaidLine
            .newBuilder()
            .setPlayerUuid(UUID.randomUUID().toString())
            .setPlayerName(by)
            .setText(text)
            .setSaidAt(now.toTimestamp())

        fun texts(
            first: String,
            second: String,
        ) = memory.between(first, second, now).map { it.text }

        chat.handle(events.chat(server, line(steve, "To nobody").setReply(true)))
        chat.handle(events.chat(server, line(steve, "Coins?").setRecipientName(rita)))
        chat.handle(events.chat(server, line(rita, "Go away").setReply(true)))
        texts(steve, rita) shouldContainExactlyInAnyOrder listOf("Coins?", "Go away")

        chat.handle(events.chat(server, line(alex, "Hi Rita").setRecipientName(rita)))
        chat.handle(events.chat(server, line(rita, "To which of them?").setReply(true)))
        texts(steve, rita) shouldContainExactlyInAnyOrder listOf("Coins?", "Go away")
        texts(alex, rita) shouldContainExactly listOf("Hi Rita")
        memory.aroundPlayer(UUID.randomUUID(), server, now).map { it.text } shouldBe emptyList()
    }

    @Test
    fun `only leaving counts as last seen`() {
        val player = UUID.randomUUID()
        val seen = InMemoryPlayerStore()
        seen.recordSeen(player, "Steve", f.clock.instant(), PlayerRank(player, "default", null))
        f.clock.advance(Duration.ofMinutes(5))
        val lastSeen = LastSeenHandler(seen)

        lastSeen.handle(events.connected(player, UUID.randomUUID()))
        seen.find(player)?.lastSeenAt shouldBe f.clock.instant().minus(Duration.ofMinutes(5))
        lastSeen.handle(events.disconnected(player, UUID.randomUUID()))

        seen.find(player)?.lastSeenAt shouldBe f.clock.instant()
    }

    private fun starting(group: Group): UUID {
        val id = f.request(group)
        f.lifecycle.podCreated(id)
        f.lifecycle.podStarted(id, "10.42.0.7")
        return id
    }

    private fun running(
        group: Group,
        players: Int,
    ): UUID = starting(group).also { heartbeats.handle(events.heartbeat(it, players)) }
}
