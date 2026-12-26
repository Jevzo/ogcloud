package io.ogwars.cloud.controller.lifecycle

import io.ogwars.cloud.controller.kube.PodGateway
import io.ogwars.cloud.controller.kube.PodLayout
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.problem.PlatformProblem
import io.ogwars.cloud.domain.runtime.RuntimeProfile
import io.ogwars.cloud.domain.server.Server
import io.ogwars.cloud.domain.server.ServerState
import io.ogwars.cloud.domain.server.TransferTarget
import io.fabric8.kubernetes.api.model.ContainerState
import io.fabric8.kubernetes.api.model.ContainerStateBuilder
import io.fabric8.kubernetes.api.model.PodBuilder
import io.fabric8.kubernetes.api.model.PodStatusBuilder
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.Duration
import java.time.Instant
import java.util.UUID

class DeadlineSweeperTest {
    private val bedwars = group(id = "bedwars", drainTimeout = Duration.ofSeconds(60))
    private val smp = group(GroupType.STATIC, id = "smp")
    private val f = LifecycleFixture(listOf(group(id = "lobby"), bedwars, smp))
    private val heartbeat = f.properties.timeouts.heartbeat
    private val sweeper = sweeper()

    @Test
    fun `a server that got no node or files is removed, says why and is no crash (D-0324)`() {
        val id = f.request(bedwars)
        f.lifecycle.podCreated(id)
        val server = f.server(id)
        val pod = f.builder.pod(server, bedwars, profileOf(bedwars), bedwars.id)
        pod.status =
            PodStatusBuilder()
                .addNewCondition()
                .withType("PodScheduled")
                .withStatus("False")
                .withReason("Unschedulable")
                .withMessage("0/3 nodes are available")
                .endCondition()
                .build()
        f.pods.create(pod)
        f.clock.advance(Duration.ofMinutes(4))

        sweeper.runOnce()

        f.state(id) shouldBe null
        // With its grace: forced away, its containers would go on beside a STATIC group's next server.
        f.pods.deleted
            .single()
            .second shouldBe null
        f.events.transitions
            .last()
            .third shouldBe "stuck in PREPARING: Unschedulable: 0/3 nodes are available"
        f.failures.failures(bedwars.id).size shouldBe 0
    }

    @Test
    fun `a server that hangs while it starts counts as a failed start`() {
        val id = f.request(bedwars)
        f.lifecycle.podCreated(id)
        f.lifecycle.podStarted(id, "10.42.0.7")
        sweepWhile(
            f.properties.timeouts.starting
                .plusSeconds(2 * SWEEP_SECONDS),
        ) {}

        f.state(id) shouldBe null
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

        sweepWhile(heartbeat.plusSeconds(SWEEP_SECONDS)) {}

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
        f.problems.standing() shouldBe emptyList()
        f.clock.advance(heartbeat.multipliedBy(10))

        sweeper.runOnce()

        listOf(a, b).map(f::state) shouldBe listOf(ServerState.RUNNING, ServerState.RUNNING)
        f.problems.standing().map { it.problem } shouldBe listOf(PlatformProblem.HEARTBEATS_STALLED)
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

    @Test
    fun `a STATIC server that hangs keeps its group waiting for the usual time only`() {
        val hung = listOf(smp, bedwars).map { running(players = 0, group = it) }
        val alive = running(players = 0)
        sweeper.runOnce()

        sweepWhile(heartbeat.plusSeconds(SWEEP_SECONDS)) { beat(alive) }

        val graces = f.pods.deleted.toMap()
        hung.map { graces.containsKey(f.server(it).podName) } shouldBe listOf(true, true)
        hung.map { graces[f.server(it).podName] } shouldBe listOf(f.properties.timeouts.stopping, null)
    }

    @Test
    fun `a good part of the network that falls silent at once but still answers is a stall`() {
        val silent = List(2) { running(players = 20) } + running(players = 20, group = smp)
        val alive = List(6) { running(players = 20) }
        silent.forEach(::answers)
        sweeper.runOnce()

        sweepWhile(heartbeat.multipliedBy(4)) { alive.forEach(::beat) }

        silent.map(f::state).distinct() shouldBe listOf(ServerState.RUNNING)
        f.problems.standing().map { it.problem } shouldBe listOf(PlatformProblem.HEARTBEATS_STALLED)
        silent.forEach { id ->
            f.clock.advance(Duration.ofMillis(500))
            beat(id)
            sweeper.runOnce()
        }
        (silent + alive).map(f::state).distinct() shouldBe listOf(ServerState.RUNNING)
    }

    @Test
    fun `servers that do not answer either, or only those of one group, are stopped for their silence`() {
        val deadNode = List(2) { running(players = 20) } + running(players = 20, group = smp)
        val hangingGame = List(3) { running(players = 20).also(::answers) }
        val alive = List(4) { running(players = 20) }
        sweeper.runOnce()

        sweepWhile(heartbeat.plusSeconds(SWEEP_SECONDS)) { alive.forEach(::beat) }

        (deadNode + hangingGame).map(f::state).distinct() shouldBe listOf(ServerState.STOPPING)
        alive.map(f::state).distinct() shouldBe listOf(ServerState.RUNNING)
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
    fun `an outage no sweep got through is a stall as well`() {
        val fleet = List(6) { running(players = 20) }
        sweepWhile(Duration.ofSeconds(100)) { fleet.forEach(::beat) }

        // Valkey is away: every sweep fails. The first heartbeat gets through before the next sweep does.
        f.clock.advance(Duration.ofMinutes(2))
        beat(fleet.first())
        sweeper.runOnce()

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
    fun `a stop that never reached Kubernetes is made up for with grace instead of force`() {
        val id = running(players = 0)
        f.lifecycle.stopNow(id, ACTOR, "admin")
        f.pods.deleted.clear()
        f.clock.advance(Duration.ofMinutes(4))

        sweeper(pods = withPod(id, deletedUntil = null)).runOnce()

        f.state(id) shouldBe ServerState.STOPPING
        f.pods.deleted shouldBe listOf(f.server(id).podName to null)
    }

    @Test
    fun `a pod that still has time to save its files is not forced away`() {
        val id = running(players = 0)
        val podName = f.server(id).podName
        f.lifecycle.stopNow(id, ACTOR, "admin")
        f.pods.deleted.clear()
        val saving = sweeper(pods = withPod(id, deletedUntil = f.clock.instant().plus(Duration.ofMinutes(10))))

        f.clock.advance(Duration.ofMinutes(9))
        saving.runOnce()
        f.pods.deleted shouldBe emptyList()

        f.clock.advance(Duration.ofMinutes(2))
        saving.runOnce()
        f.pods.deleted shouldBe listOf(podName to Duration.ZERO)
        f.state(id) shouldBe null
    }

    @Test
    fun `a STATIC server waits as long as an earlier one saves its world to the volume (D-0323)`() {
        val id = f.request(smp)
        val earlier = f.builder.pod(server(smp), smp, profileOf(smp), smp.id)
        f.pods.create(earlier)
        sweepWhile(Duration.ofMinutes(9)) {}
        f.state(id) shouldBe ServerState.REQUESTED

        // Its turn comes only now, so its time starts now, also for a leader who never saw the earlier pod.
        f.pods.delete(earlier.metadata.name)
        sweepWhile(Duration.ofMinutes(4)) {}
        f.state(id) shouldBe ServerState.REQUESTED
        sweeper().apply { startLeading() }.runOnce()
        f.state(id) shouldBe ServerState.REQUESTED

        sweepWhile(Duration.ofMinutes(2)) {}
        f.state(id) shouldBe null
    }

    @ParameterizedTest
    @EnumSource(value = GroupType::class, names = ["STATIC", "DYNAMIC"])
    fun `only a STATIC server's files may take longer than its deadline, since they are kept (D-0323)`(
        type: GroupType,
    ) {
        val group = if (type == GroupType.STATIC) smp else bedwars
        val id = f.request(group)
        f.lifecycle.podCreated(id)
        val pod = f.builder.pod(f.server(id), group, profileOf(group), group.id)
        pod.status = loaderIs(ContainerStateBuilder().withNewRunning().endRunning().build())
        f.pods.create(pod)
        f.clock.advance(Duration.ofHours(1))

        sweeper.runOnce()
        f.state(id) shouldBe ServerState.PREPARING.takeIf { type == GroupType.STATIC }

        // The server's container still has to start, for which there is the usual time.
        val loaded = f.clock.instant().toString()
        pod.status =
            loaderIs(
                ContainerStateBuilder()
                    .withNewTerminated()
                    .withFinishedAt(loaded)
                    .endTerminated()
                    .build(),
            )
        sweeper.runOnce()
        f.state(id) shouldBe ServerState.PREPARING.takeIf { type == GroupType.STATIC }
        f.clock.advance(
            f.properties.timeouts.preparing
                .plusSeconds(1),
        )
        sweeper.runOnce()
        f.state(id) shouldBe null
    }

    @Test
    fun `a STATIC server whose files never came has no more time than others`() {
        val id = f.request(smp)
        f.lifecycle.podCreated(id)
        val pod = f.builder.pod(f.server(id), smp, profileOf(smp), smp.id)
        pod.status =
            loaderIs(
                ContainerStateBuilder()
                    .withNewWaiting()
                    .withReason("ErrImagePull")
                    .endWaiting()
                    .build(),
            )
        f.pods.create(pod)
        f.clock.advance(
            f.properties.timeouts.preparing
                .plusSeconds(1),
        )

        sweeper.runOnce()

        f.state(id) shouldBe null
    }

    private fun loaderIs(state: ContainerState) =
        PodStatusBuilder()
            .addNewInitContainerStatus()
            .withName(PodLayout.LOADER_CONTAINER)
            .withState(state)
            .endInitContainerStatus()
            .build()

    @Test
    fun `a server whose end was interrupted is forgotten and its pod left to finish`() {
        val id = running(players = 0)
        val record = checkNotNull(f.servers.get(id))
        f.servers.compareAndSet(record.revision, record.value.copy(state = ServerState.STOPPED))

        sweeper.runOnce()

        f.state(id) shouldBe null
        f.pods.deleted shouldBe emptyList()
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
                ) {
                    if (failures-- > 0) throw IllegalStateException("Kafka unavailable")
                    f.events.transferPlayers(fromServer, target)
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

    /** Kubernetes still has the server's pod, which it was told to delete by [deletedUntil], if at all. */
    private fun withPod(
        id: UUID,
        deletedUntil: Instant?,
    ): PodGateway {
        val pod =
            PodBuilder()
                .withNewMetadata()
                .withName(f.server(id).podName)
                .withDeletionTimestamp(deletedUntil?.toString())
                .endMetadata()
                .build()
        return object : PodGateway by f.pods {
            override fun listOf(groupId: GroupId) = listOf(pod)
        }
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
        f.problems,
        f.properties,
        f.clock,
        SimpleMeterRegistry(),
    )

    private fun profileOf(group: Group) = checkNotNull(RuntimeProfile.find(group.profileId))

    private fun server(group: Group) =
        Server(UUID.randomUUID(), group.id, group.type, group.profileId, ServerState.RUNNING, f.clock.instant())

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

    /** Kubernetes finds its port open. */
    private fun answers(id: UUID) {
        val group = f.server(id).groupId.let { checkNotNull(f.groupStore.find(it)).value }
        val pod = f.builder.pod(f.server(id), group, profileOf(group), group.id)
        pod.status =
            PodStatusBuilder()
                .addNewCondition()
                .withType("Ready")
                .withStatus("True")
                .endCondition()
                .build()
        f.pods.create(pod)
    }

    private fun running(
        players: Int,
        group: Group = bedwars,
    ): UUID {
        val id = f.request(group)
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
