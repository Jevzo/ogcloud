package io.ogwars.cloud.controller.lifecycle

import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.server.ServerState
import io.ogwars.cloud.domain.server.TransferTarget
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.UUID

class DeadlineSweeperTest {
    private val bedwars = group(id = "bedwars", drainTimeout = Duration.ofSeconds(60))
    private val f = LifecycleFixture(listOf(group(id = "lobby"), bedwars))
    private val sweeper =
        DeadlineSweeper(
            f.servers,
            f.groupStore,
            f.network,
            f.policy,
            f.lifecycle,
            f.pods,
            f.refusals,
            f.events,
            f.properties,
            f.clock,
            SimpleMeterRegistry(),
        )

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
        f.clock.advance(Duration.ofSeconds(31))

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
        f.clock.advance(Duration.ofSeconds(31))

        sweeper.runOnce()

        listOf(a, b).map(f::state) shouldBe listOf(ServerState.RUNNING, ServerState.RUNNING)
    }

    @Test
    fun `a silent server among heartbeating ones is stopped`() {
        val silent = running(players = 0)
        f.clock.advance(Duration.ofSeconds(31))
        val alive = running(players = 0)

        sweeper.runOnce()

        f.state(silent) shouldBe ServerState.STOPPING
        f.state(alive) shouldBe ServerState.RUNNING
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
        val sweeper =
            DeadlineSweeper(
                f.servers,
                f.groupStore,
                f.network,
                f.policy,
                f.lifecycle,
                f.pods,
                f.refusals,
                flaky,
                f.properties,
                f.clock,
                SimpleMeterRegistry(),
            )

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

    private fun running(players: Int): UUID {
        val id = f.request(bedwars)
        f.lifecycle.podCreated(id)
        f.lifecycle.podStarted(id, "10.42.0.7")
        f.lifecycle.heartbeat(id, players, maxPlayers = 50, at = f.clock.instant())
        return id
    }

    private companion object {
        val ACTOR = Actor.system("test")
    }
}
