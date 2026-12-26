package io.ogwars.cloud.controller.lifecycle

import io.ogwars.cloud.controller.config.LifecycleProperties
import io.ogwars.cloud.controller.kube.PodGateway
import io.ogwars.cloud.controller.kube.PodLabels
import io.ogwars.cloud.controller.kube.PodRefusedException
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.server.ServerState
import io.fabric8.kubernetes.api.model.Pod
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Duration

class ProvisionerTest {
    private val lobby = group(id = "lobby")
    private val smp = group(GroupType.STATIC, id = "smp")
    private val arena = group(id = "arena")

    @Test
    fun `creates pods oldest first within the per-run budget`() {
        val f = fixture(LifecycleProperties(provisioning = LifecycleProperties.Provisioning(podsPerRun = 2)))
        val ids = List(3) { f.request(lobby).also { f.clock.advance(Duration.ofSeconds(1)) } }

        f.provisioner().runOnce()

        f.pods.created.map { it.metadata.labels["cloud.ogwars.io/server-id"] } shouldContainExactly
            ids.take(2).map(Any::toString)
        ids.map(f::state) shouldContainExactly
            listOf(ServerState.PREPARING, ServerState.PREPARING, ServerState.REQUESTED)
    }

    @Test
    fun `stops at the cap of preparing servers`() {
        val f =
            fixture(
                LifecycleProperties(provisioning = LifecycleProperties.Provisioning(podsPerRun = 5, maxPreparing = 1)),
            )
        f.request(lobby)
        f.request(lobby)

        f.provisioner().runOnce()
        f.provisioner().runOnce()

        f.pods.created.size shouldBe 1
    }

    @Test
    fun `one group's servers never take every place`() {
        val f =
            fixture(
                LifecycleProperties(provisioning = LifecycleProperties.Provisioning(podsPerRun = 5, maxPreparing = 4)),
            )
        val many = List(4) { f.request(arena).also { f.clock.advance(Duration.ofSeconds(1)) } }
        val other = f.request(lobby)

        repeat(2) { f.provisioner().runOnce() }

        many.map(f::state) shouldContainExactly List(2) { ServerState.PREPARING } + List(2) { ServerState.REQUESTED }
        f.state(other) shouldBe ServerState.PREPARING
    }

    @Test
    fun `STATIC servers that fetch a large world keep no other group waiting`() {
        val f =
            fixture(
                LifecycleProperties(provisioning = LifecycleProperties.Provisioning(podsPerRun = 5, maxPreparing = 1)),
            )
        val fetching = f.request(smp)
        f.provisioner().runOnce()
        val waiting = f.request(lobby)

        f.provisioner().runOnce()
        f.state(waiting) shouldBe ServerState.REQUESTED
        f.clock.advance(
            f.properties.timeouts.preparing
                .plusSeconds(1),
        )
        f.provisioner().runOnce()

        listOf(fetching, waiting).map(f::state) shouldContainExactly List(2) { ServerState.PREPARING }
    }

    @Test
    fun `waits for the EULA`() {
        val f = LifecycleFixture(listOf(lobby), eulaAccepted = false)
        f.request(lobby)

        f.provisioner().runOnce()

        f.pods.created.shouldBeEmpty()
    }

    @Test
    fun `holds back a group in crash-loop backoff`() {
        val f = fixture()
        val failed = f.request(lobby)
        f.lifecycle.podCreated(failed)
        f.lifecycle.podEnded(failed, PodEnd.FAILED, "crashed")
        val waiting = f.request(lobby)

        f.provisioner().runOnce()

        f.pods.created.shouldBeEmpty()
        f.state(waiting) shouldBe ServerState.REQUESTED
    }

    @Test
    fun `creates the volume claim for a STATIC server`() {
        val f = fixture()
        f.request(smp)

        f.provisioner().runOnce()

        f.pods.claims.map { it.metadata.name } shouldContainExactly listOf("static-smp")
    }

    @Test
    fun `ends servers of a deleted group`() {
        val f = fixture()
        val orphan = f.request(group(id = "gone"))
        f.removeGroup(group(id = "gone").id)

        f.provisioner().runOnce()

        f.state(orphan) shouldBe null
    }

    @Test
    fun `a group whose pods can never be built is paused, not asked for ever (D-0324)`() {
        val f = fixture()
        val invalid =
            object : PodGateway by f.pods {
                override fun create(pod: Pod): Unit =
                    throw PodRefusedException(
                        "spec.containers[0]: Invalid value",
                        IllegalStateException(),
                        forGood = true,
                    )
            }
        val unknownProfile = f.request(lobby.copy(profileId = "paper-0.1"))
        val refused = f.request(arena)

        f.provisioner(invalid).runOnce()

        listOf(unknownProfile, refused).map(f::state) shouldContainExactly listOf(null, null)
        listOf(lobby, arena).map { f.failures.failures(it.id).size } shouldContainExactly listOf(1, 1)
        f.events.transitions.map { it.third } shouldContainAll
            listOf(
                "cannot be built: Unknown runtime profile paper-0.1",
                "cannot be built: spec.containers[0]: Invalid value",
            )
    }

    @Test
    fun `a stop that lands while the pod is created removes the pod again`() {
        val f = fixture()
        val id = f.request(lobby)
        val stopMidway =
            object : PodGateway by f.pods {
                override fun create(pod: Pod) {
                    f.pods.create(pod)
                    f.lifecycle.stopNow(id, Actor.system("test"), "admin")
                }
            }

        f.provisioner(stopMidway).runOnce()

        f.pods.deleted shouldHaveSize 2
    }

    // Two leaders for a moment: the other one may be further along by the time this one's pod call returns.
    @Test
    fun `a server that got further while its pod was created keeps it`() {
        val f = fixture()
        val id = f.request(lobby)
        val otherLeader =
            object : PodGateway by f.pods {
                override fun create(pod: Pod) {
                    f.pods.create(pod)
                    f.lifecycle.podCreated(id)
                    f.lifecycle.podStarted(id, "10.42.0.7")
                }
            }

        f.provisioner(otherLeader).runOnce()

        f.state(id) shouldBe ServerState.STARTING
        f.pods.deleted.shouldBeEmpty()
    }

    @Test
    fun `a STATIC server waits until no other pod uses the group's volume`() {
        val f = fixture()
        val earlier = f.request(smp)
        f.provisioner().runOnce()
        // Its record is lost, as in a Valkey failover, while the pod runs on.
        f.servers.delete(f.server(earlier))
        val next = f.request(smp)

        f.provisioner().runOnce()

        f.state(next) shouldBe ServerState.REQUESTED
        f.pods.created.size shouldBe 1

        f.pods.delete(
            f.pods.created
                .single()
                .metadata.name,
        )
        f.provisioner().runOnce()

        f.state(next) shouldBe ServerState.PREPARING
    }

    // A quota used up, say: only that group waits, however many servers it asks for.
    @Test
    fun `a group whose pods Kubernetes refuses holds up no other`() {
        val f = fixture(LifecycleProperties(provisioning = LifecycleProperties.Provisioning(podsPerRun = 2)))
        val refused = List(3) { f.request(arena).also { f.clock.advance(Duration.ofSeconds(1)) } }
        val waiting = f.request(lobby)
        var asked = 0
        var full = true
        val quota =
            object : PodGateway by f.pods {
                override fun create(pod: Pod) {
                    if (full && pod.metadata.labels[PodLabels.GROUP] == arena.id.value) {
                        asked++
                        throw PodRefusedException("exceeded quota: game", IllegalStateException())
                    }
                    f.pods.create(pod)
                }
            }

        f.provisioner(quota).runOnce()

        f.state(waiting) shouldBe ServerState.PREPARING
        refused.map(f::state).distinct() shouldContainExactly listOf(ServerState.REQUESTED)
        asked shouldBe 1
        f.refusals.of(arena.id) shouldBe "exceeded quota: game"

        full = false
        f.provisioner(quota).runOnce()

        f.state(refused.first()) shouldBe ServerState.PREPARING
        f.refusals.of(arena.id) shouldBe null
    }

    private fun fixture(properties: LifecycleProperties = LifecycleProperties()) =
        LifecycleFixture(listOf(lobby, smp, arena, group(id = "gone")), properties = properties)

    private fun LifecycleFixture.provisioner(gateway: PodGateway = pods) =
        Provisioner(servers, groupStore, network, breaker, builder, gateway, lifecycle, refusals, properties, clock)
}
