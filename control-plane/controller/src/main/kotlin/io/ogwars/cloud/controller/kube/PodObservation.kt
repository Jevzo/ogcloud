package io.ogwars.cloud.controller.kube

import io.ogwars.cloud.controller.lifecycle.PodEnd
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.fabric8.kubernetes.api.model.ContainerState
import io.fabric8.kubernetes.api.model.Pod
import java.time.Instant
import java.util.UUID

/** What a pod's status means for its server; pure, so every case is unit-tested. */
sealed interface PodObservation {
    val serverId: UUID

    data class Started(
        override val serverId: UUID,
        val host: String,
    ) : PodObservation

    data class Ended(
        override val serverId: UUID,
        val end: PodEnd,
        val reason: String,
    ) : PodObservation

    companion object {
        /** Null for pods that are not ours or have nothing new to report (still pending). */
        fun of(pod: Pod): PodObservation? {
            val serverId = serverId(pod) ?: return null
            val status = pod.status ?: return null
            val server = status.containerStatuses.orEmpty().find { it.name == PodLayout.SERVER_CONTAINER }
            val terminated = server?.state?.terminated
            val isDeleted = pod.metadata.deletionTimestamp != null
            return when {
                // Kubernetes itself ended the pod, for example for want of memory on the node; that is no crash (D-0324).
                status.phase == PHASE_FAILED && status.reason != null -> {
                    Ended(serverId, PodEnd.STOPPED, described(status.reason, status.message))
                }

                // Also while it is being deleted, as for a pod of a higher priority.
                isDeleted && (terminated != null || status.phase == PHASE_FAILED) -> {
                    val exit = terminated?.let { "server exited with ${it.exitCode}" } ?: "server never ran"
                    Ended(serverId, PodEnd.STOPPED, "$exit, its pod was being deleted")
                }

                status.phase == PHASE_FAILED -> {
                    // The loader leaves why it gave up, without which a bad template would only show in the pod's log.
                    val loader = sidecar(pod, PodLayout.LOADER_CONTAINER)?.terminated?.message
                    Ended(serverId, PodEnd.FAILED, terminated?.reason ?: loader ?: "pod failed")
                }

                status.phase == PHASE_SUCCEEDED -> {
                    Ended(serverId, PodEnd.STOPPED, "pod completed")
                }

                // With a native sidecar the pod outlives its server container, so the container's exit decides.
                terminated != null -> {
                    val end = if (terminated.exitCode == 0) PodEnd.STOPPED else PodEnd.FAILED
                    // Kubernetes' reason tells an out-of-memory kill (137, OOMKilled) from the server stopping itself.
                    val why = terminated.reason?.let { " ($it)" }.orEmpty()
                    Ended(serverId, end, "server exited with ${terminated.exitCode}$why")
                }

                server?.state?.running != null && status.podIP != null -> {
                    Started(serverId, status.podIP)
                }

                else -> {
                    null
                }
            }
        }

        /** Whether Kubernetes finds the pod's server answering on its port. */
        fun isReady(pod: Pod): Boolean =
            pod.status
                ?.conditions
                .orEmpty()
                .any { it.type == READY && it.status == "True" }

        /** What keeps a pod from starting, as far as Kubernetes says: no node with room for it, or no image. */
        fun waitingFor(pod: Pod): String? {
            val status = pod.status ?: return null
            val unscheduled = status.conditions.orEmpty().find { it.type == POD_SCHEDULED && it.status == "False" }
            if (unscheduled != null) return described(unscheduled.reason, unscheduled.message)
            return (status.initContainerStatuses.orEmpty() + status.containerStatuses.orEmpty())
                .mapNotNull { it.state?.waiting }
                .firstOrNull { it.reason != null && it.reason !in ON_ITS_WAY }
                ?.let { described(it.reason, it.message) }
        }

        private fun described(
            reason: String?,
            message: String?,
        ) = listOfNotNull(reason, message).joinToString(": ")

        fun deleted(pod: Pod): PodObservation? = serverId(pod)?.let { Ended(it, PodEnd.STOPPED, "pod deleted") }

        /**
         * Why a STATIC server's files are on its volume alone (D-0320): it is over, or its pod is [gone], and its agent
         * finished no push. Null while the agent may still push, once it has, and when no server ran.
         */
        fun unsavedReason(
            pod: Pod,
            gone: Boolean,
        ): String? {
            if (pod.metadata?.labels?.get(PodLabels.GROUP_TYPE) != STATIC) return null
            val server = server(pod)
            val over = server?.terminated != null || (gone && server?.running != null)
            if (!over) return null
            val agent = sidecar(pod, PodLayout.AGENT_CONTAINER)?.terminated
            return when {
                agent == null -> "its pod was gone before a push finished".takeIf { gone }
                agent.exitCode == 0 -> null
                else -> agent.message?.trim() ?: "its push was cut off (exit ${agent.exitCode})"
            }
        }

        /**
         * Whether the pod's server ended although nobody had asked for it, as after a crash. Its exit code does not tell:
         * Fabric, NeoForge and 1.8.8 leave with 0 then too. The pod is deleted either way, but only after such an end.
         */
        fun endedOnItsOwn(pod: Pod): Boolean {
            val ended = server(pod)?.terminated?.finishedAt?.let(Instant::parse) ?: return false
            val graceEnds = pod.metadata.deletionTimestamp?.let(Instant::parse) ?: return true
            // Both times are cut to whole seconds, and a server that is asked to stop takes longer than that.
            return !ended.isAfter(graceEnds.minusSeconds(pod.metadata.deletionGracePeriodSeconds ?: 0))
        }

        /** Whether the template loader is at work, which gives up by itself. */
        fun isLoading(pod: Pod): Boolean = sidecar(pod, PodLayout.LOADER_CONTAINER)?.running != null

        /** When the template loader was done; null while it is not, or if it never ran. */
        fun loadedAt(pod: Pod): Instant? =
            sidecar(pod, PodLayout.LOADER_CONTAINER)?.terminated?.finishedAt?.let(Instant::parse)

        private fun server(pod: Pod): ContainerState? =
            pod.status
                ?.containerStatuses
                .orEmpty()
                .find { it.name == PodLayout.SERVER_CONTAINER }
                ?.state

        private fun sidecar(
            pod: Pod,
            name: String,
        ): ContainerState? =
            pod.status
                ?.initContainerStatuses
                .orEmpty()
                .find { it.name == name }
                ?.state

        fun serverId(pod: Pod): UUID? =
            pod.metadata?.labels?.get(PodLabels.SERVER_ID)?.let {
                runCatching { UUID.fromString(it) }.getOrNull()
            }

        fun groupId(pod: Pod): GroupId? =
            pod.metadata
                ?.labels
                ?.get(PodLabels.GROUP)
                ?.let(GroupId::parseOrNull)

        /** When the server's container started; the pod's own age stands in while Kubernetes does not say. */
        fun startedAt(pod: Pod): Instant? =
            server(pod)
                ?.running
                ?.startedAt
                .let { it ?: pod.metadata?.creationTimestamp }
                ?.let(Instant::parse)

        private val STATIC = GroupType.STATIC.name.lowercase()
        private const val PHASE_FAILED = "Failed"
        private const val POD_SCHEDULED = "PodScheduled"
        private const val READY = "Ready"

        /** What every container waits for at first. */
        private val ON_ITS_WAY = setOf("PodInitializing", "ContainerCreating")
        private const val PHASE_SUCCEEDED = "Succeeded"
    }
}
