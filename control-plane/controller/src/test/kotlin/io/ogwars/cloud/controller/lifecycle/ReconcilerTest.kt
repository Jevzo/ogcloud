package io.ogwars.cloud.controller.lifecycle

import io.ogwars.cloud.controller.TestCluster
import io.ogwars.cloud.controller.TestValkey
import io.ogwars.cloud.controller.config.PodProperties
import io.ogwars.cloud.controller.kube.FabricPodGateway
import io.ogwars.cloud.controller.kube.PodGateway
import io.ogwars.cloud.controller.kube.PodLabels
import io.ogwars.cloud.controller.kube.PodLayout
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.server.ServerState
import io.ogwars.cloud.domain.session.PlayerSession
import io.ogwars.cloud.livestate.ValkeyKeys
import io.ogwars.cloud.livestate.ValkeySessionStore
import io.fabric8.kubernetes.api.model.Pod
import io.fabric8.kubernetes.api.model.PodStatusBuilder
import io.fabric8.kubernetes.client.dsl.base.PatchContext
import io.fabric8.kubernetes.client.dsl.base.PatchType
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

/** Drift is injected directly into Kubernetes and Valkey, then one reconciler run must repair it. */
class ReconcilerTest {
    private val lobby = group(id = "lobby")
    private val proxy = group(GroupType.PROXY, id = "proxy")
    private val f = LifecycleFixture(listOf(lobby, proxy))
    private val client = TestCluster.client()
    private val gateway =
        FabricPodGateway(client, PodProperties("ghcr.io/jevzo/ogcloud", "2.0.0", "gateway:9443", namespace = NAMESPACE))
    private val sessions = ValkeySessionStore(TestValkey.connection)
    private val reconciler = reconciler(f.lifecycle)

    init {
        TestCluster.createServerNamespace(NAMESPACE)
        client.pods().inNamespace(NAMESPACE).delete()
    }

    @AfterEach
    fun close() {
        client.close()
    }

    @Test
    fun `an orphan pod of a known group is restored from its labels`() {
        val id = UUID.randomUUID()
        createPod(lobby, id)

        reconciler.runOnce()

        f.state(id) shouldBe ServerState.PREPARING
        f.events.transitions
            .last()
            .third shouldBe "restored from its pod"
    }

    @Test
    fun `pods that match no group or carry no valid id are deleted`() {
        val ghost = createPod(group(id = "ghost"), UUID.randomUUID())
        val unlabelled =
            client
                .pods()
                .inNamespace(NAMESPACE)
                .resource(
                    TestCluster.serverPod(NAMESPACE, "lobby-unlabelled", UUID.randomUUID()).apply {
                        metadata.labels[PodLabels.SERVER_ID] =
                            "nope"
                    },
                ).create()
                .metadata.name

        reconciler.runOnce()

        runBlocking { eventually(TIMEOUT) { listOf(ghost, unlabelled).mapNotNull(::livePod) shouldBe emptyList() } }
    }

    @Test
    fun `a server whose pod vanished is ended, a requested one is left alone`() {
        val vanished = running(lobby)
        val requested = f.request(lobby)

        reconciler.runOnce()

        f.state(vanished) shouldBe null
        f.state(requested) shouldBe ServerState.REQUESTED
    }

    @Test
    fun `a terminating pod keeps its server until the pod is gone`() {
        val id = running(lobby)
        val name = createPod(lobby, id, finalizer = true)
        f.lifecycle.stopNow(id, ACTOR, "stop")
        client
            .pods()
            .inNamespace(NAMESPACE)
            .withName(name)
            .delete()
        val session = session(id)

        try {
            reconciler.runOnce()

            f.state(id) shouldBe ServerState.STOPPING
            sessions.get(session)?.value?.proxyId shouldBe id
        } finally {
            client
                .pods()
                .inNamespace(NAMESPACE)
                .withName(name)
                // A merge patch needs no resourceVersion, so status updates in between cannot conflict.
                .patch(PatchContext.of(PatchType.JSON_MERGE), """{"metadata":{"finalizers":null}}""")
        }
    }

    @Test
    fun `a stop whose delete never arrived is repeated with the pod's own grace`() {
        val id = running(lobby)
        f.pods.created += pod(lobby, id)
        f.lifecycle.stopNow(id, ACTOR, "stop")
        f.pods.deleted.clear()

        reconciler(f.lifecycle, f.pods).runOnce()

        f.pods.deleted shouldContainExactly listOf(f.server(id).podName to null)
        f.state(id) shouldBe ServerState.STOPPING
    }

    // On a dead node nobody ends it, and its server would count as running, without a deadline or a replacement.
    @Test
    fun `a server whose pod somebody else deletes is stopping`() {
        val id = running(lobby)
        f.pods.created += pod(lobby, id).also { it.metadata.deletionTimestamp = f.clock.instant().toString() }

        reconciler(f.lifecycle, f.pods).runOnce()

        f.state(id) shouldBe ServerState.STOPPING
    }

    @Test
    fun `a server that is stopping keeps the time its pod was given`() {
        val id = running(lobby)
        f.pods.created += pod(lobby, id).also { it.metadata.deletionTimestamp = f.clock.instant().toString() }
        f.lifecycle.kill(id, ACTOR, "kill")
        f.pods.deleted.clear()

        reconciler(f.lifecycle, f.pods).runOnce()

        f.pods.deleted shouldBe emptyList()
    }

    @Test
    fun `a forgotten server's pod that nobody ends is forced away`() {
        val forgotten = pod(lobby, UUID.randomUUID())
        forgotten.metadata.deletionTimestamp = f.clock.instant().toString()
        f.pods.created += forgotten
        val reconciler = reconciler(f.lifecycle, f.pods)

        f.clock.advance(f.properties.timeouts.stopping)
        reconciler.runOnce()
        f.pods.deleted shouldBe emptyList()

        f.clock.advance(Duration.ofSeconds(1))
        reconciler.runOnce()
        f.pods.deleted shouldContainExactly listOf(forgotten.metadata.name to Duration.ZERO)
    }

    // The agent of a STATIC server pushes after the server's container ended (D-0123).
    @Test
    fun `a pod whose server ended by itself keeps its time to save`() {
        val ended = pod(lobby, UUID.randomUUID())
        ended.status =
            PodStatusBuilder()
                .withPhase("Running")
                .addNewContainerStatus()
                .withName(PodLayout.SERVER_CONTAINER)
                .withNewState()
                .withNewTerminated()
                .withExitCode(0)
                .endTerminated()
                .endState()
                .endContainerStatus()
                .build()
        f.pods.created += ended

        reconciler(f.lifecycle, f.pods).runOnce()

        f.pods.deleted shouldContainExactly listOf(ended.metadata.name to null)
    }

    @Test
    fun `sessions on a vanished proxy are dropped`() {
        val liveProxy = running(proxy).also { createPod(proxy, it) }
        val onLiveProxy = session(liveProxy)
        val onGoneProxy = session(UUID.randomUUID())

        reconciler.runOnce()

        sessions.onlinePlayers() shouldBe setOf(onLiveProxy)
        sessions.get(onGoneProxy) shouldBe null
    }

    // Without heartbeats, as while Kafka is away, nothing else writes a running server's record.
    @Test
    fun `the record of a server whose pod is there never expires`() {
        val id = running(lobby).also { createPod(lobby, it) }
        val record = ValkeyKeys.server(id)
        TestValkey.connection.sync().expire(record, 60)

        reconciler.runOnce()

        TestValkey.connection.sync().ttl(record) shouldBeGreaterThan 60
    }

    @Test
    fun `one pod that cannot be restored does not keep the others from it`() {
        val ids = List(3) { UUID.randomUUID() }.onEach { createPod(lobby, it) }
        val events =
            object : ServerEvents by f.events {
                var failed = false

                override fun stateChanged(
                    change: ServerChange,
                    actor: Actor,
                    reason: String,
                ) {
                    if (!failed) {
                        failed = true
                        throw IllegalStateException("simulated")
                    }
                    f.events.stateChanged(change, actor, reason)
                }
            }
        val lifecycle =
            LifecycleService(f.servers, f.groupStore, f.network, f.pods, events, f.breaker, f.policy, f.clock)

        reconciler(lifecycle).runOnce()

        ids.map(f::state).distinct() shouldBe listOf(ServerState.PREPARING)
        f.events.transitions.size shouldBe 2
    }

    @Test
    fun `a pod's safe-to-evict annotation follows its server's players`() {
        val id = running(lobby)
        val pod = createPod(lobby, id)

        fun annotation() = livePod(pod).metadata.annotations?.get(PodLabels.SAFE_TO_EVICT)

        f.lifecycle.heartbeat(id, players = 3, maxPlayers = 50, at = f.clock.instant().plusSeconds(1))
        reconciler.runOnce()
        annotation() shouldBe "false"

        f.lifecycle.heartbeat(id, players = 0, maxPlayers = 50, at = f.clock.instant().plusSeconds(2))
        reconciler.runOnce()
        annotation() shouldBe "true"
    }

    @Test
    fun `servers on a node that was cordoned unseen drain`() {
        val id = running(lobby)
        f.lifecycle.heartbeat(id, players = 3, maxPlayers = 50, at = f.clock.instant())
        val pod = createPod(lobby, id)
        val node = runBlocking { eventually(TIMEOUT) { checkNotNull(livePod(pod).spec.nodeName) } }
        TestCluster.setUnschedulable(client, node, true)

        try {
            reconciler.runOnce()
        } finally {
            TestCluster.setUnschedulable(client, node, false)
        }

        f.state(id) shouldBe ServerState.DRAINING
        f.events.transitions
            .last()
            .third shouldBe "node $node is cordoned"
    }

    @Test
    fun `a run without drift changes nothing`() {
        val id = running(lobby).also { createPod(lobby, it) }
        val before = f.events.transitions.toList()

        reconciler.runOnce()

        f.state(id) shouldBe ServerState.RUNNING
        f.events.transitions shouldContainExactly before
    }

    private fun reconciler(
        lifecycle: LifecycleService,
        pods: PodGateway = gateway,
    ) = Reconciler(
        f.servers,
        sessions,
        f.groupStore,
        pods,
        lifecycle,
        f.properties,
        f.clock,
        SimpleMeterRegistry(),
    )

    private fun running(group: Group): UUID {
        val id = f.request(group)
        f.lifecycle.podCreated(id)
        f.lifecycle.podStarted(id, "10.42.0.7")
        f.lifecycle.heartbeat(id, players = 0, maxPlayers = 50, at = f.clock.instant())
        return id
    }

    /** With [finalizer], a deleted pod stays visible as terminating until the test releases it. */
    private fun createPod(
        group: Group,
        id: UUID,
        finalizer: Boolean = false,
    ): String {
        val pod = pod(group, id).apply { if (finalizer) metadata.finalizers = listOf(HOLD_FINALIZER) }
        return client
            .pods()
            .inNamespace(NAMESPACE)
            .resource(pod)
            .create()
            .metadata.name
    }

    private fun pod(
        group: Group,
        id: UUID,
    ): Pod {
        val name = "${group.id}-${id.toString().replace("-", "")}"
        val labels =
            mapOf(
                PodLabels.GROUP to group.id.value,
                PodLabels.GROUP_TYPE to group.type.name.lowercase(),
                PodLabels.PROFILE to group.profileId,
            )
        return TestCluster.serverPod(NAMESPACE, name, id, labels)
    }

    private fun session(proxyId: UUID): UUID {
        val player = UUID.randomUUID()
        sessions.put(
            PlayerSession(player, "p${player.toString().take(8)}", proxyId, null, "default", 0, f.clock.instant()),
        )
        return player
    }

    private fun livePod(name: String) =
        client
            .pods()
            .inNamespace(NAMESPACE)
            .withName(name)
            .get()

    private companion object {
        const val NAMESPACE = "reconcile-test"
        const val HOLD_FINALIZER = "test.ogwars.io/hold"
        val ACTOR = Actor.system("test")
        val TIMEOUT = 30.seconds
    }
}
