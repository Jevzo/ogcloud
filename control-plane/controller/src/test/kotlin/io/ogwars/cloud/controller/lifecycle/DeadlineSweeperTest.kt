package io.ogwars.cloud.controller.lifecycle

import io.ogwars.cloud.controller.kube.PodGateway
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.server.Server
import io.ogwars.cloud.domain.server.ServerState
import io.ogwars.cloud.domain.server.TransferTarget
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.Duration
import java.util.UUID

class DeadlineSweeperTest {
    private val bedwars = group(id = "bedwars", drainTimeout = Duration.ofSeconds(60))
    private val f = LifecycleFixture(listOf(group(id = "lobby"), bedwars))
    private val heartbeat = f.properties.timeouts.heartbeat
    private val sweeper = sweeper()

    @Test
    fun `a server stuck in PREPARING is removed and counts as a failed start`() {
        val id = f.request(bedwars)
        f.lifecycle.podCreated(id)
        f.clock.advance(Duration.ofMinutes(4))

        sweeper.runOnce()

        f.state(id) shouldBe null
        f.pods.deleted
            .single()
            .second shouldBe Duration.ZERO
        f.failures.failures(bedwars.id).size shouldBe 1
    }

    @Test
    fun `a server Kubernetes never took a pod for ends with the reason`() {
        val id = f.request(bedwars)
        f.refusals.refused(bedwars.id, "exceeded quota: game")
        f.clock.advance(Duration.ofMinutes(6))

        sweeper.runOnce()

        f.state(id) shouldBe null
        f.events.transitions
            .last()
            .third shouldBe "stuck in REQUESTED: exceeded quota: game"
    }

    @Test
    fun `a running server without heartbeats is stopped`() {
        val id = running(players = 0)
        sweeper.runOnce()
        f.clock.advance(heartbeat.plusSeconds(1))

        sweeper.runOnce()

        f.state(id) shouldBe ServerState.STOPPING
    }

    @Test
    fun `players of a drained-out server are transferred once`() {
        val id = running(players = 5)
        f.lifecycle.drain(id, ACTOR, "scale down")
        f.clock.advance(Duration.ofSeconds(61))
        f.lifecycle.heartbeat(id, players = 5, maxPlayers = 50, at = f.clock.instant())

        sweeper.runOnce()
        sweeper.runOnce()

        f.events.transfers shouldContainExactly listOf(id to TransferTarget.ToGroup(GroupId("lobby")))
    }

    @Test
    fun `when every running server is silent the pipeline is stalled and nobody is stopped`() {
        val a = running(players = 0)
        val b = running(players = 0)
        sweeper.runOnce()
        f.clock.advance(heartbeat.multipliedBy(10))

        sweeper.runOnce()

        listOf(a, b).map(f::state) shouldBe listOf(ServerState.RUNNING, ServerState.RUNNING)
    }

    @Test
    fun `a silent server among heartbeating ones is stopped`() {
        val silent = running(players = 0)
        val alive = running(players = 0)
        sweeper.runOnce()

        sweepWhile(heartbeat.plusSeconds(SWEEP_SECONDS)) { beat(alive) }

        f.state(silent) shouldBe ServerState.STOPPING
        f.state(alive) shouldBe ServerState.RUNNING
    }

    @ParameterizedTest
    @ValueSource(longs = [25, 60, 88, 95, 600])
    fun `heartbeats that return one by one after a stall stop nobody`(stallSeconds: Long) {
        val fleet = List(10) { running(players = 20) }
        sweeper.runOnce()
        sweepWhile(Duration.ofSeconds(stallSeconds)) {}

        fleet.forEach { id ->
            f.clock.advance(Duration.ofMillis(500))
            beat(id)
            sweeper.runOnce()
        }

        fleet.map(f::state).distinct() shouldBe listOf(ServerState.RUNNING)
    }

    @Test
    fun `a server that stays silent after a stall is stopped in the end`() {
        val dead = running(players = 0)
        val alive = running(players = 0)
        sweeper.runOnce()
        sweepWhile(heartbeat.multipliedBy(2)) {}

        sweepWhile(heartbeat.minusSeconds(SWEEP_SECONDS)) { beat(alive) }
        f.state(dead) shouldBe ServerState.RUNNING
        sweepWhile(Duration.ofSeconds(SWEEP_SECONDS * 3)) { beat(alive) }

        f.state(dead) shouldBe ServerState.STOPPING
    }

    @Test
    fun `a new leader gives every server its full time`() {
        val quiet = running(players = 0)
        val alive = running(players = 0)
        sweeper.runOnce()
        f.clock.advance(heartbeat.plusSeconds(1))
        beat(alive)
        val takingOver = sweeper()
        takingOver.startLeading()

        takingOver.runOnce()

        f.state(quiet) shouldBe ServerState.RUNNING
    }

    @Test
    fun `a server that starts during a stall gets its time once heartbeats return`() {
        val fleet = List(2) { running(players = 0) }
        val starting = f.request(bedwars).also(f.lifecycle::podCreated)
        f.lifecycle.podStarted(starting, "10.42.0.8")
        sweeper.runOnce()

        sweepWhile(
            f.properties.timeouts.starting
                .multipliedBy(2),
        ) {}
        f.state(starting) shouldBe ServerState.STARTING
        sweepWhile(
            f.properties.timeouts.starting
                .plusSeconds(SWEEP_SECONDS * 2),
        ) { fleet.forEach(::beat) }

        f.state(starting) shouldBe null
        f.failures.failures(bedwars.id).size shouldBe 1
    }

    @Test
    fun `servers whose records were lost in a stall are neither killed nor counted as failed starts`() {
        val fleet = List(5) { restored() }
        sweeper.runOnce()

        sweepWhile(Duration.ofMinutes(30)) {}
        fleet.map(f::state).distinct() shouldBe listOf(ServerState.STARTING)
        val (hung, back) = fleet.first() to fleet.drop(1)
        sweepWhile(
            f.properties.timeouts.starting
                .plusSeconds(SWEEP_SECONDS * 2),
        ) { back.forEach(::beat) }

        f.state(hung) shouldBe ServerState.STOPPING
        // Its own grace period, so a STATIC server still saves its world.
        f.pods.deleted.map { it.second } shouldBe listOf(null)
        f.failures.failures(bedwars.id).size shouldBe 0
    }

    @Test
    fun `one server that cannot be ended does not keep the sweep from the others`() {
        val stuck = List(3) { f.request(bedwars).also(f.lifecycle::podCreated) }
        val refusing =
            object : PodGateway by f.pods {
                override fun delete(
                    podName: String,
                    grace: Duration?,
                ) {
                    if (f.pods.deleted.isEmpty()) {
                        f.pods.deleted += podName to grace
                        throw IllegalStateException("the API server refuses")
                    }
                    f.pods.delete(podName, grace)
                }
            }
        f.clock.advance(Duration.ofMinutes(4))

        sweeper(pods = refusing).runOnce()

        stuck.map(f::state).count { it == null } shouldBe 2
    }

    @Test
    fun `a stopping server of a deleted group is forced away after the deadline`() {
        val id = running(players = 0)
        val podName =
            f.servers
                .get(id)
                ?.value
                ?.podName
        f.removeGroup(bedwars.id)
        sweeper.runOnce()
        f.clock.advance(Duration.ofMinutes(4))

        sweeper.runOnce()

        f.state(id) shouldBe null
        f.pods.deleted.last() shouldBe Pair(podName, Duration.ZERO)
    }

    @Test
    fun `a transfer that failed to publish is sent again`() {
        val id = running(players = 5)
        f.lifecycle.drain(id, ACTOR, "scale down")
        f.clock.advance(Duration.ofSeconds(61))
        f.lifecycle.heartbeat(id, players = 5, maxPlayers = 50, at = f.clock.instant())
        var failures = 1
        val flaky =
            object : ServerEvents by f.events {
                override fun transferPlayers(
                    fromServer: UUID,
                    target: TransferTarget,
                    reason: String,
                ) {
                    if (failures-- > 0) throw IllegalStateException("Kafka unavailable")
                    f.events.transferPlayers(fromServer, target, reason)
                }
            }
        val sweeper = sweeper(events = flaky)

        shouldThrow<IllegalStateException> { sweeper.runOnce() }
        sweeper.runOnce()

        f.events.transfers.map { it.first } shouldBe listOf(id)
    }

    @Test
    fun `servers of a deleted group stop`() {
        val id = running(players = 0)
        f.removeGroup(bedwars.id)

        sweeper.runOnce()

        f.state(id) shouldBe ServerState.STOPPING
    }

    private fun sweeper(
        pods: PodGateway = f.pods,
        events: ServerEvents = f.events,
    ) = DeadlineSweeper(
        f.servers,
        f.groupStore,
        f.network,
        f.policy,
        f.lifecycle,
        pods,
        f.refusals,
        events,
        f.properties,
        f.clock,
        SimpleMeterRegistry(),
    )

    private fun beat(id: UUID) = f.lifecycle.heartbeat(id, players = 20, maxPlayers = 50, at = f.clock.instant())

    /** Sweeps every few seconds for [duration], with [beats] arriving before each one. */
    private fun sweepWhile(
        duration: Duration,
        beats: () -> Unit,
    ) = repeat((duration.toSeconds() / SWEEP_SECONDS).toInt()) {
        f.clock.advance(Duration.ofSeconds(SWEEP_SECONDS))
        beats()
        sweeper.runOnce()
    }

    /** A server the reconciler brought back from its running pod. */
    private fun restored(): UUID {
        val id = UUID.randomUUID()
        val now = f.clock.instant()
        val startedAt = now.minus(Duration.ofHours(2))
        f.lifecycle.restore(
            Server(id, bedwars.id, bedwars.type, bedwars.profileId, ServerState.STARTING, now, startedAt = startedAt),
        )
        return id
    }

    private fun running(players: Int): UUID {
        val id = f.request(bedwars)
        f.lifecycle.podCreated(id)
        f.lifecycle.podStarted(id, "10.42.0.7")
        f.lifecycle.heartbeat(id, players, maxPlayers = 50, at = f.clock.instant())
        return id
    }

    private companion object {
        val ACTOR = Actor.system("test")
        const val SWEEP_SECONDS = 5L
    }
}
