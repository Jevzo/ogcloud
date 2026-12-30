package io.ogwars.cloud.controller.lifecycle

import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.server.Server
import io.ogwars.cloud.domain.server.ServerState
import io.ogwars.cloud.domain.store.StartFailure
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.UUID

class LifecycleServiceTest {
    private val lobby = group(id = "lobby")
    private val f = LifecycleFixture(listOf(lobby))
    private val clock = f.clock
    private val servers = f.servers
    private val failures = f.failures
    private val pods = f.pods
    private val events = f.events
    private val properties = f.properties
    private val lifecycle = f.lifecycle

    @Test
    fun `a server walks from REQUESTED to RUNNING and each step is published once`() {
        val id = request()

        lifecycle.podCreated(id)
        lifecycle.podCreated(id)
        lifecycle.podStarted(id, "10.42.0.7")
        lifecycle.heartbeat(id, players = 0, maxPlayers = 50, at = clock.instant())

        val server = servers.get(id)?.value
        server?.state shouldBe ServerState.RUNNING
        server?.host shouldBe "10.42.0.7"
        server?.port shouldBe 25565
        events.transitions.map { it.second } shouldContainExactly
            listOf(ServerState.REQUESTED, ServerState.PREPARING, ServerState.STARTING, ServerState.RUNNING)
    }

    @Test
    fun `a repeated request keeps the first server`() {
        val id = request()
        lifecycle.request(id, lobby.id, GroupType.DYNAMIC, "paper-26.3", ACTOR)

        events.transitions.size shouldBe 1
    }

    @Test
    fun `a gateway whose clock is ahead does not silence the others`() {
        val id = running()
        lifecycle.heartbeat(id, players = 20, maxPlayers = 50, at = clock.instant().plusSeconds(3_600))
        clock.advance(Duration.ofSeconds(5))

        lifecycle.heartbeat(id, players = 3, maxPlayers = 50, at = clock.instant())

        f.server(id).players shouldBe 3
    }

    @Test
    fun `a heartbeat never waits for Kubernetes`() {
        val id = running()

        lifecycle.heartbeat(id, players = 3, maxPlayers = 50, at = clock.instant())

        // The reconciler marks occupied pods; a slow API server would hold up every other server's heartbeats here.
        pods.safeToEvict shouldBe emptyMap()
    }

    @Test
    fun `a server that ran before its record was lost is no failed start when it crashes`() {
        val id = UUID.randomUUID()
        val now = clock.instant()
        val startedAt = now.minusSeconds(60)
        lifecycle.restore(
            Server(id, lobby.id, lobby.type, lobby.profileId, ServerState.STARTING, now, startedAt = startedAt),
        )

        lifecycle.podEnded(id, PodEnd.FAILED, "server exited with 137")

        f.failures.failures(lobby.id).size shouldBe 0
    }

    @Test
    fun `heartbeats of a stopping server change nothing`() {
        val id = running()
        lifecycle.kill(id, ACTOR, "test")

        lifecycle.heartbeat(id, players = 5, maxPlayers = 50, at = clock.instant())

        servers.get(id)?.value?.state shouldBe ServerState.STOPPING
        servers.get(id)?.value?.players shouldBe 0
    }

    @Test
    fun `a graceful stop drains an occupied server and stops an empty one`() {
        val occupied = running(players = 4)
        val empty = running(players = 0)

        lifecycle.stop(occupied, ACTOR, "scale down")
        lifecycle.stop(empty, ACTOR, "scale down")

        servers.get(occupied)?.value?.state shouldBe ServerState.DRAINING
        servers.get(empty)?.value?.state shouldBe ServerState.STOPPING
        pods.deleted shouldContainExactly listOf(podName(empty) to null)
    }

    @Test
    fun `a server the autoscaler drains can come back`() {
        val id = running(players = 4)
        lifecycle.drain(id, ACTOR, "scale down", scaledDown = true)
        f.server(id).scaledDown shouldBe true

        lifecycle.undrain(id, ACTOR, "load")

        f.state(id) shouldBe ServerState.RUNNING
        f.server(id).scaledDown shouldBe false
    }

    @Test
    fun `a server that somebody stops never comes back, not even one the autoscaler drained before (D-0324)`() {
        val stopped = running(players = 4)
        val both = running(players = 4)
        lifecycle.drain(both, ACTOR, "scale down", scaledDown = true)

        listOf(stopped, both).forEach { lifecycle.stop(it, ACTOR, "admin") }
        lifecycle.drain(both, ACTOR, "scale down", scaledDown = true)
        listOf(stopped, both).forEach { lifecycle.undrain(it, ACTOR, "load") }

        listOf(stopped, both).map(f::state) shouldContainExactly List(2) { ServerState.DRAINING }
        // Taking over the drain is no change anybody has to hear of.
        events.transitions.count { it.second == ServerState.DRAINING } shouldBe 2
    }

    @Test
    fun `servers of a deleted group stop instead of draining`() {
        val id = running(players = 4)
        f.removeGroup(GroupId("lobby"))

        lifecycle.drain(id, ACTOR, "group deleted")

        servers.get(id)?.value?.state shouldBe ServerState.STOPPING
    }

    @Test
    fun `a kill ends the pod at once, but not before its containers have ended`() {
        val id = running()

        lifecycle.kill(id, ACTOR, "admin")

        pods.deleted shouldContainExactly listOf(podName(id) to Duration.ofSeconds(1))
    }

    @Test
    fun `a server without a pod ends as soon as it is stopped`() {
        val id = request()

        lifecycle.stop(id, ACTOR, "admin")

        servers.get(id) shouldBe null
        events.transitions.map { it.second } shouldContainExactly
            listOf(ServerState.REQUESTED, ServerState.STOPPING, ServerState.STOPPED)
        failures.failures(lobby.id) shouldBe emptyList()
    }

    @Test
    fun `an ended pod removes the server from live state`() {
        val id = running()

        lifecycle.podEnded(id, PodEnd.STOPPED, "pod deleted")

        servers.get(id) shouldBe null
        events.transitions.last() shouldBe Triple(ServerState.RUNNING, ServerState.STOPPED, "pod deleted")
    }

    @Test
    fun `failed starts pause the group after five failures`() {
        repeat(properties.crashLoop.pauseAfter) { failedStart() }

        failures.isPaused(lobby.id) shouldBe true
        events.pausedGroups shouldContainExactly listOf(lobby.id)
    }

    @Test
    fun `servers whose process exits before their first heartbeat pause the group too`() {
        // The informer may see the container running for a moment before the JVM dies, e.g. on a bad flag.
        repeat(properties.crashLoop.pauseAfter) {
            val id = request()
            lifecycle.podCreated(id)
            lifecycle.podStarted(id, "10.42.0.7")
            lifecycle.podEnded(id, PodEnd.FAILED, "server exited with 1")
        }

        failures.isPaused(lobby.id) shouldBe true
        failures.last(lobby.id) shouldBe StartFailure(clock.instant(), "server exited with 1")
    }

    @Test
    fun `a server that starts ends the group's row of failures`() {
        repeat(properties.crashLoop.pauseAfter - 1) { failedStart() }
        running()
        failures.failures(lobby.id) shouldBe emptyList()

        repeat(properties.crashLoop.pauseAfter - 1) { failedStart() }

        failures.isPaused(lobby.id) shouldBe false
    }

    @Test
    fun `a server that ran before its record was lost says nothing about the group's starts`() {
        failedStart()
        val id = UUID.randomUUID()
        val now = clock.instant()
        lifecycle.restore(
            Server(
                id,
                lobby.id,
                lobby.type,
                lobby.profileId,
                ServerState.STARTING,
                now,
                startedAt = now.minusSeconds(9),
            ),
        )

        lifecycle.heartbeat(id, players = 0, maxPlayers = 50, at = now)

        servers.get(id)?.value?.state shouldBe ServerState.RUNNING
        failures.failures(lobby.id).size shouldBe 1
    }

    @Test
    fun `starts that Kubernetes ended do not count as crashes (D-0324)`() {
        repeat(properties.crashLoop.pauseAfter) {
            val id = request()
            lifecycle.podCreated(id)
            lifecycle.podEnded(id, PodEnd.STOPPED, "Evicted")
        }

        failures.failures(lobby.id) shouldBe emptyList()
    }

    @Test
    fun `a STATIC group never gets a second server, whoever asks`() {
        val smp = group(GroupType.STATIC, id = "smp")
        val s = LifecycleFixture(listOf(smp))

        val first = s.lifecycle.request(UUID.randomUUID(), smp.id, smp.type, smp.profileId, ACTOR)
        val second = s.lifecycle.request(UUID.randomUUID(), smp.id, smp.type, smp.profileId, ACTOR)

        (first != null) shouldBe true
        second shouldBe null
        s.servers.listByGroup(smp.id).map { it.value.id } shouldBe listOf(first?.id)
    }

    @Test
    fun `a pending server we stopped does not count as a crash`() {
        repeat(properties.crashLoop.pauseAfter) {
            val id = request()
            lifecycle.podCreated(id)
            lifecycle.stopNow(id, ACTOR, "group deleted")
            lifecycle.podEnded(id, PodEnd.FAILED, "pod deleted while starting")
        }

        failures.failures(lobby.id) shouldBe emptyList()
    }

    @Test
    fun `an ended pod reported twice ends the server once`() {
        val id = running()

        lifecycle.podEnded(id, PodEnd.STOPPED, "pod deleted")
        lifecycle.podEnded(id, PodEnd.STOPPED, "pod deleted")

        events.transitions.count { it.second == ServerState.STOPPED } shouldBe 1
    }

    @Test
    fun `a record whose deletion was interrupted goes with the next report`() {
        val id = running()
        val record = checkNotNull(servers.get(id))
        servers.compareAndSet(record.revision, record.value.copy(state = ServerState.STOPPED))

        lifecycle.podEnded(id, PodEnd.STOPPED, "pod deleted")

        servers.get(id) shouldBe null
    }

    @Test
    fun `a server that ran does not count as a failed start`() {
        val id = running()

        lifecycle.podEnded(id, PodEnd.FAILED, "crashed later")

        failures.failures(lobby.id) shouldBe emptyList()
    }

    private fun request(): UUID = f.request(lobby)

    private fun failedStart() {
        val id = request()
        lifecycle.podCreated(id)
        lifecycle.podEnded(id, PodEnd.FAILED, "container failed")
    }

    private fun running(players: Int = 0): UUID {
        val id = request()
        lifecycle.podCreated(id)
        lifecycle.podStarted(id, "10.42.0.7")
        lifecycle.heartbeat(id, players, maxPlayers = 50, at = clock.instant())
        return id
    }

    private fun podName(id: UUID) = servers.get(id)?.value?.podName ?: "lobby-${id.toString().replace("-", "")}"

    private companion object {
        val ACTOR = Actor.system("test")
    }
}
