package io.ogwars.cloud.controller.kube

import io.ogwars.cloud.controller.config.PodProperties
import io.ogwars.cloud.controller.lifecycle.LifecycleFixture
import io.ogwars.cloud.controller.lifecycle.UnsavedWorlds
import io.ogwars.cloud.domain.group.GroupId
import io.fabric8.kubernetes.api.model.Pod
import io.fabric8.kubernetes.api.model.PodBuilder
import io.fabric8.kubernetes.client.KubernetesClient
import io.fabric8.kubernetes.client.informers.ResourceEventHandler
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import org.junit.jupiter.api.Test
import java.util.UUID

/** What a real cluster shows only by chance: the watch broke, and the pod was gone when it came back. */
class PodWatcherEventsTest {
    private val f = LifecycleFixture(emptyList())
    private val handler = slot<ResourceEventHandler<Pod>>()
    private val client =
        mockk<KubernetesClient> {
            every {
                pods().inNamespace(any()).withLabel(any<String>(), any()).inform(capture(handler), any())
            } returns mockk()
            every { nodes().inform(any(), any()) } returns mockk()
        }

    // Its agent may have finished the push in between.
    @Test
    fun `only a pod whose end was seen leaves its world unsaved`() {
        val settings = PodProperties("ghcr.io/jevzo/ogcloud", "2.0.0", "gateway:9443")
        PodWatcher(client, settings, f.lifecycle, UnsavedWorlds(f.unsaved, f.events), f.pods).startLeading()

        handler.captured.onDelete(running("missed"), true)
        handler.captured.onDelete(running("seen"), false)

        f.unsaved.isMarked(GroupId("missed")) shouldBe false
        f.unsaved.isMarked(GroupId("seen")) shouldBe true
    }

    private fun running(group: String) =
        PodBuilder()
            .withNewMetadata()
            .withName("$group-1")
            .addToLabels(PodLabels.SERVER_ID, UUID.randomUUID().toString())
            .addToLabels(PodLabels.GROUP, group)
            .addToLabels(PodLabels.GROUP_TYPE, "static")
            .endMetadata()
            .withNewStatus()
            .addNewContainerStatus()
            .withName(PodLayout.SERVER_CONTAINER)
            .withNewState()
            .withNewRunning()
            .endRunning()
            .endState()
            .endContainerStatus()
            .endStatus()
            .build()
}
