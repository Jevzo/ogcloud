package io.ogwars.cloud.domain.server

import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.group
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.Duration
import java.time.Instant

class LifecyclePolicyTest {
    // A zero deadline would clean up every server the moment it is requested (D-0179's chart values).
    @ParameterizedTest
    @CsvSource("requested", "preparing", "starting", "heartbeat", "stopping", "transferGrace")
    fun `every timeout must be positive`(state: String) {
        val zero = Duration.ZERO
        shouldThrow<IllegalArgumentException> {
            when (state) {
                "requested" -> LifecycleTimeouts(requested = zero)
                "preparing" -> LifecycleTimeouts(preparing = zero)
                "starting" -> LifecycleTimeouts(starting = zero)
                "heartbeat" -> LifecycleTimeouts(heartbeat = zero)
                "stopping" -> LifecycleTimeouts(stopping = zero)
                else -> LifecycleTimeouts(transferGrace = Duration.ofSeconds(-1))
            }
        }.message shouldContain state
    }

    private val policy = LifecyclePolicy()
    private val lobby = GroupId("lobby")
    private val dynamicGroup = group()

    @ParameterizedTest
    @CsvSource("REQUESTED, 301", "PREPARING, 181", "STARTING, 301", "STOPPING, 181")
    fun `servers stuck before RUNNING or in STOPPING are cleaned up`(
        state: ServerState,
        seconds: Long,
    ) {
        val stuck = server(state = state)

        overdueAction(stuck, dynamicGroup, lobby, T0.plusSeconds(seconds)).shouldBeInstanceOf<OverdueAction.CleanUp>()
        overdueAction(stuck, dynamicGroup, lobby, T0.plusSeconds(seconds - 2)) shouldBe OverdueAction.None
    }

    @Test
    fun `a running server without heartbeat for 90s is stopped`() {
        val running = server(lastHeartbeatAt = T0)

        overdueAction(running, dynamicGroup, lobby, T0.plusSeconds(90)) shouldBe OverdueAction.None
        overdueAction(running, dynamicGroup, lobby, T0.plusSeconds(91)).shouldBeInstanceOf<OverdueAction.Stop>()
    }

    @Test
    fun `silence counts from when heartbeats arrive, and not at all while they do not`() {
        val running = server(lastHeartbeatAt = T0)
        val later = T0.plusSeconds(600)

        overdueAction(running, dynamicGroup, lobby, later, heartbeatsSince = null) shouldBe OverdueAction.None
        overdueAction(running, dynamicGroup, lobby, later, later.minusSeconds(90)) shouldBe OverdueAction.None
        overdueAction(running, dynamicGroup, lobby, later, later.minusSeconds(91))
            .shouldBeInstanceOf<OverdueAction.Stop>()
        overdueAction(server(state = ServerState.STARTING), dynamicGroup, lobby, later, heartbeatsSince = null) shouldBe
            OverdueAction.None
    }

    @Test
    fun `a restored server that never reports is stopped, not cleaned up`() {
        val restored = server(state = ServerState.STARTING).copy(startedAt = T0.minusSeconds(3600))

        overdueAction(restored, dynamicGroup, lobby, T0.plusSeconds(301)).shouldBeInstanceOf<OverdueAction.Stop>()
    }

    @Test
    fun `an empty draining server stops right away`() {
        val draining = server(state = ServerState.DRAINING, players = 0)

        overdueAction(draining, dynamicGroup, lobby, T0).shouldBeInstanceOf<OverdueAction.Stop>()
    }

    @Test
    fun `after the drain timeout players are transferred, then the server is forced down`() {
        val draining = server(state = ServerState.DRAINING, players = 3, lastHeartbeatAt = T0.plusSeconds(85))
        val minecraft = group(id = "bedwars")

        overdueAction(draining, minecraft, lobby, T0.plusSeconds(59)) shouldBe OverdueAction.None
        overdueAction(draining, minecraft, lobby, T0.plusSeconds(60)) shouldBe
            OverdueAction.TransferPlayers(TransferTarget.ToGroup(lobby))
        overdueAction(draining, minecraft, lobby, T0.plusSeconds(90)).shouldBeInstanceOf<OverdueAction.Stop>()
    }

    @Test
    fun `draining proxies with players are never forced down while they heartbeat`() {
        val later = T0.plus(Duration.ofHours(2))
        val proxy =
            server(state = ServerState.DRAINING, groupType = GroupType.PROXY, players = 10, lastHeartbeatAt = later)
        val proxies = group(type = GroupType.PROXY, id = "proxy")

        overdueAction(proxy, proxies, lobby, later) shouldBe OverdueAction.None
    }

    @Test
    fun `a draining server that stops heartbeating is stopped`() {
        val hung = server(state = ServerState.DRAINING, groupType = GroupType.PROXY, players = 40, lastHeartbeatAt = T0)

        overdueAction(hung, group(type = GroupType.PROXY, id = "proxy"), lobby, T0.plusSeconds(91))
            .shouldBeInstanceOf<OverdueAction.Stop>()
    }

    @Test
    fun `drain stops at once when empty or when the group has no drain timeout`() {
        policy.drainAction(server(players = 0), dynamicGroup) shouldBe DrainAction.STOP_NOW
        policy.drainAction(server(players = 4), group(drainTimeout = Duration.ZERO)) shouldBe DrainAction.STOP_NOW
        policy.drainAction(server(players = 4), dynamicGroup) shouldBe DrainAction.DRAIN
        policy.drainAction(server(state = ServerState.DRAINING), dynamicGroup) shouldBe DrainAction.DRAIN
        policy.drainAction(server(state = ServerState.STARTING, players = 4), dynamicGroup) shouldBe DrainAction.IGNORE
    }

    @Test
    fun `graceful stop drains running servers and stops pending ones`() {
        policy.gracefulStopAction(server()) shouldBe GracefulStopAction.DRAIN
        policy.gracefulStopAction(server(state = ServerState.PREPARING)) shouldBe GracefulStopAction.STOP_NOW
        policy.gracefulStopAction(server(state = ServerState.DRAINING)) shouldBe GracefulStopAction.DRAIN
        policy.gracefulStopAction(server(state = ServerState.STOPPING)) shouldBe GracefulStopAction.IGNORE
    }

    @Test
    fun `a dynamic server's game state counts from its start until it is gone`() {
        listOf(ServerState.STARTING, ServerState.RUNNING, ServerState.DRAINING).forEach { state ->
            policy.gameStateAction(server(state = state), GameState.INGAME) shouldBe GameStateAction.UPDATE
        }
        policy.gameStateAction(server(state = ServerState.STOPPING), GameState.INGAME) shouldBe GameStateAction.IGNORE
        policy.gameStateAction(server(groupType = GroupType.STATIC), GameState.INGAME) shouldBe GameStateAction.IGNORE
    }

    @Test
    fun `ENDING ends the game of a server that has players, draining or not`() {
        policy.gameStateAction(server(), GameState.ENDING) shouldBe GameStateAction.END_GAME
        policy.gameStateAction(server(state = ServerState.DRAINING), GameState.ENDING) shouldBe GameStateAction.END_GAME
        // Its next heartbeat makes it RUNNING and brings the state again.
        policy.gameStateAction(server(state = ServerState.STARTING), GameState.ENDING) shouldBe GameStateAction.IGNORE
    }

    @Test
    fun `a heartbeat's game state is news until the record and its state follow it`() {
        policy.isNews(server(), GameState.INGAME) shouldBe true
        policy.isNews(server(), GameState.LOBBY) shouldBe false
        policy.isNews(server(groupType = GroupType.STATIC), GameState.LOBBY) shouldBe false
        policy.isNews(server(gameState = GameState.ENDING), GameState.ENDING) shouldBe true
        policy.isNews(server(state = ServerState.DRAINING, gameState = GameState.ENDING), GameState.ENDING) shouldBe
            false
    }

    @Test
    fun `players of a proxy are kicked, everyone else goes to the default group`() {
        policy.transferTarget(server(groupType = GroupType.PROXY), lobby) shouldBe TransferTarget.Kick
        policy.transferTarget(server(groupType = GroupType.STATIC), lobby) shouldBe TransferTarget.ToGroup(lobby)
        policy.transferTarget(server(), lobby) shouldBe TransferTarget.ToGroup(lobby)
    }

    private fun overdueAction(
        server: Server,
        group: Group,
        defaultGroupId: GroupId,
        now: Instant,
        heartbeatsSince: Instant? = T0,
    ) = policy.overdueAction(server, group, defaultGroupId, now, heartbeatsSince)
}
