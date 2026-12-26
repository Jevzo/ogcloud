package io.ogwars.cloud.controller.kube

import io.ogwars.cloud.controller.lifecycle.PodEnd
import io.fabric8.kubernetes.api.model.ContainerState
import io.fabric8.kubernetes.api.model.ContainerStateBuilder
import io.fabric8.kubernetes.api.model.ContainerStatusBuilder
import io.fabric8.kubernetes.api.model.Pod
import io.fabric8.kubernetes.api.model.PodBuilder
import io.fabric8.kubernetes.api.model.PodConditionBuilder
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID

class PodObservationTest {
    private val id = UUID.fromString("0192d2c1-1a2b-7c3d-8e4f-123456789abc")
    private val grace = Duration.ofMinutes(10)

    @Test
    fun `a pending pod reports nothing`() {
        PodObservation.of(pod("Pending")) shouldBe null
    }

    @Test
    fun `a running server container with an address has started`() {
        PodObservation.of(pod("Running", running = true, ip = "10.42.0.9")) shouldBe
            PodObservation.Started(id, "10.42.0.9")
    }

    @Test
    fun `a failed pod ends with a failure`() {
        PodObservation.of(pod("Failed")) shouldBe PodObservation.Ended(id, PodEnd.FAILED, "pod failed")
    }

    @Test
    fun `a completed pod ends normally`() {
        PodObservation.of(pod("Succeeded")) shouldBe PodObservation.Ended(id, PodEnd.STOPPED, "pod completed")
    }

    @Test
    fun `the server container's exit decides while the sidecar still runs`() {
        PodObservation.of(pod("Running", exitCode = 1)) shouldBe
            PodObservation.Ended(id, PodEnd.FAILED, "server exited with 1")
        PodObservation.of(pod("Running", exitCode = 0)) shouldBe
            PodObservation.Ended(id, PodEnd.STOPPED, "server exited with 0")
    }

    @Test
    fun `an exit names Kubernetes' reason, so an out-of-memory kill shows`() {
        PodObservation.of(pod("Running", exitCode = 137, reason = "OOMKilled")) shouldBe
            PodObservation.Ended(id, PodEnd.FAILED, "server exited with 137 (OOMKilled)")
    }

    @Test
    fun `a pod that Kubernetes ended is no crash, whatever its containers say (D-0324)`() {
        val evicted = pod("Failed", exitCode = 137)
        evicted.status.reason = "Evicted"
        evicted.status.message = "The node was low on resource: memory."
        val preempted = pod("Running", exitCode = 143).apply { metadata.deletionTimestamp = "2026-10-26T12:00:00Z" }

        PodObservation.of(evicted) shouldBe
            PodObservation.Ended(id, PodEnd.STOPPED, "Evicted: The node was low on resource: memory.")
        PodObservation.of(preempted) shouldBe
            PodObservation.Ended(id, PodEnd.STOPPED, "server exited with 143, its pod was being deleted")
    }

    @Test
    fun `a pod deleted while its files were fetched is no crash either`() {
        val deleted = pod("Failed", loader = waiting("PodInitializing", null))
        deleted.metadata.deletionTimestamp = "2026-12-26T12:00:00Z"

        PodObservation.of(deleted) shouldBe
            PodObservation.Ended(id, PodEnd.STOPPED, "server never ran, its pod was being deleted")
    }

    @Test
    fun `a pod that waits says for what`() {
        val unscheduled = pod("Pending")
        unscheduled.status.conditions =
            listOf(
                PodConditionBuilder()
                    .withType("PodScheduled")
                    .withStatus("False")
                    .withReason("Unschedulable")
                    .withMessage("0/3 nodes are available: 3 Insufficient memory.")
                    .build(),
            )

        PodObservation.waitingFor(unscheduled) shouldBe "Unschedulable: 0/3 nodes are available: 3 Insufficient memory."
        PodObservation.waitingFor(
            pod("Pending", loader = waiting("ImagePullBackOff", "Back-off pulling image")),
        ) shouldBe
            "ImagePullBackOff: Back-off pulling image"
        PodObservation.waitingFor(pod("Pending", loader = waiting("PodInitializing", null))) shouldBe null
        PodObservation.waitingFor(pod("Pending", loader = running())) shouldBe null
    }

    @Test
    fun `pods without a valid server id are ignored`() {
        PodObservation.of(pod("Failed").apply { metadata.labels[PodLabels.SERVER_ID] = "not-a-uuid" }) shouldBe null
    }

    @Test
    fun `a failed start names what the loader could not do`() {
        val pod = pod("Failed", loader = terminated(1, "template: unreadable archive"))

        PodObservation.of(pod) shouldBe
            PodObservation.Ended(id, PodEnd.FAILED, "template: unreadable archive")
    }

    @Test
    fun `a STATIC server's files are unsaved once its agent ended without a finished push`() {
        val failed = pod("Running", exitCode = 0, agent = terminated(1, "upload: status 507"), type = "static")
        val cutOff = pod("Failed", exitCode = 137, agent = terminated(137, null), type = "static")

        PodObservation.unsavedReason(failed, gone = false) shouldBe "upload: status 507"
        PodObservation.unsavedReason(cutOff, gone = false) shouldBe "its push was cut off (exit 137)"
        PodObservation.unsavedReason(failed.typed("dynamic"), gone = true) shouldBe null
    }

    @Test
    fun `while the agent pushes nothing is known yet, unless its pod is gone`() {
        val pushing = pod("Running", exitCode = 1, agent = running(), type = "static")
        val killed = pod("Running", running = true, agent = running(), type = "static")

        PodObservation.unsavedReason(pushing, gone = false) shouldBe null
        PodObservation.unsavedReason(pushing, gone = true) shouldBe "its pod was gone before a push finished"
        PodObservation.unsavedReason(killed, gone = false) shouldBe null
        PodObservation.unsavedReason(killed, gone = true) shouldBe "its pod was gone before a push finished"
    }

    @Test
    fun `a finished push and a server that never ran leave nothing unsaved`() {
        val saved = pod("Succeeded", exitCode = 0, agent = terminated(0, null), type = "static")
        val neverRan = pod("Pending", agent = running(), type = "static")

        PodObservation.unsavedReason(saved, gone = true) shouldBe null
        PodObservation.unsavedReason(neverRan, gone = true) shouldBe null
    }

    // PodWatcher deletes a pod whose server ended, so by the time its agent has saved, both kinds are being deleted.
    @Test
    fun `a server ended on its own if it did before anybody asked for its pod's end`() {
        val crashed = pod("Running", agent = running(), type = "static", endedAt = "2026-12-26T10:00:00Z")
        val stopped = pod("Running", agent = running(), type = "static", endedAt = "2026-12-26T10:00:07Z")
        val stillRuns = pod("Running", running = true, agent = running(), type = "static")

        PodObservation.endedOnItsOwn(crashed) shouldBe true
        PodObservation.endedOnItsOwn(crashed.deletedAt("2026-12-26T10:00:00Z")) shouldBe true
        PodObservation.endedOnItsOwn(stopped.deletedAt("2026-12-26T10:00:01Z")) shouldBe false
        PodObservation.endedOnItsOwn(stillRuns) shouldBe false
        PodObservation.endedOnItsOwn(stillRuns.deletedAt("2026-12-26T10:00:01Z")) shouldBe false
    }

    private fun Pod.typed(type: String) = apply { metadata.labels[PodLabels.GROUP_TYPE] = type }

    /** Kubernetes names the end of the grace, not the moment somebody asked. */
    private fun Pod.deletedAt(time: String) =
        apply {
            metadata.deletionGracePeriodSeconds = grace.toSeconds()
            metadata.deletionTimestamp = Instant.parse(time).plus(grace).toString()
        }

    private fun running() = ContainerStateBuilder().withNewRunning().endRunning().build()

    private fun waiting(
        reason: String,
        message: String?,
    ) = ContainerStateBuilder()
        .withNewWaiting()
        .withReason(reason)
        .withMessage(message)
        .endWaiting()
        .build()

    private fun terminated(
        exitCode: Int,
        message: String?,
    ) = ContainerStateBuilder()
        .withNewTerminated()
        .withExitCode(exitCode)
        .withMessage(message)
        .endTerminated()
        .build()

    private fun pod(
        phase: String,
        running: Boolean = false,
        ip: String? = null,
        exitCode: Int? = null,
        reason: String? = null,
        loader: ContainerState = ContainerState(),
        agent: ContainerState = ContainerState(),
        type: String = "dynamic",
        endedAt: String? = null,
    ): Pod {
        val state =
            ContainerStateBuilder()
                .apply {
                    if (running) withNewRunning().endRunning()
                    if (exitCode != null) withNewTerminated().withExitCode(exitCode).withReason(reason).endTerminated()
                    if (endedAt != null) withNewTerminated().withExitCode(0).withFinishedAt(endedAt).endTerminated()
                }.build()
        return PodBuilder()
            .withNewMetadata()
            .withName("lobby-pod")
            .withLabels<String, String>(
                mutableMapOf(PodLabels.SERVER_ID to id.toString(), PodLabels.GROUP_TYPE to type),
            ).endMetadata()
            .withNewStatus()
            .withPhase(phase)
            .withPodIP(ip)
            .withContainerStatuses(
                ContainerStatusBuilder().withName(PodLayout.SERVER_CONTAINER).withState(state).build(),
            ).withInitContainerStatuses(
                ContainerStatusBuilder().withName(PodLayout.LOADER_CONTAINER).withState(loader).build(),
                ContainerStatusBuilder().withName(PodLayout.AGENT_CONTAINER).withState(agent).build(),
            ).endStatus()
            .build()
    }
}
