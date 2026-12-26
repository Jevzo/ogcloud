package io.ogwars.cloud.controller.kube

import io.ogwars.cloud.controller.config.PodProperties
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.server.Server
import io.fabric8.kubernetes.api.model.PersistentVolumeClaim
import io.fabric8.kubernetes.api.model.Pod
import io.fabric8.kubernetes.client.KubernetesClient
import io.fabric8.kubernetes.client.KubernetesClientException
import io.fabric8.kubernetes.client.dsl.base.PatchContext
import io.fabric8.kubernetes.client.dsl.base.PatchType
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Duration
import java.util.UUID

/** Kubernetes answered and refused a pod or its volume; [message] is its reason. */
class PodRefusedException(
    message: String,
    cause: Throwable,
    /** What was asked for is invalid, so asking again cannot help, unlike with a quota that is used up. */
    val forGood: Boolean = false,
) : RuntimeException(message, cause)

/** The pod operations the lifecycle needs. */
interface PodGateway {
    /**
     * Creates the pod; an existing pod of that name counts as created (a retried provisioning).
     * @throws PodRefusedException when Kubernetes refuses it
     */
    fun create(pod: Pod)

    /** Deletes the pod; [grace] null uses the pod's own grace period, zero kills it. A missing pod is fine. */
    fun delete(
        podName: String,
        grace: Duration? = null,
    )

    fun setSafeToEvict(
        podName: String,
        safe: Boolean,
    )

    /**
     * Creates or updates the claim. One whose change is refused, as most storage refuses another size, stays as it is.
     * @throws PodRefusedException when Kubernetes refuses a new claim
     */
    fun ensureVolumeClaim(claim: PersistentVolumeClaim)

    /** Every server pod, read fresh from the API server rather than an informer cache. */
    fun list(): List<Pod>

    /** The group's pods, terminating ones included, read fresh like [list]. */
    fun listOf(groupId: GroupId): List<Pod>

    /**
     * Another pod that still uses the volume of a STATIC group's [server]. The volume is for one pod, and an earlier one
     * may still save its world, or lack its record.
     */
    fun volumeHolder(server: Server): Pod? =
        if (server.groupType == GroupType.STATIC) {
            listOf(server.groupId).find { it.metadata.name != server.podName }
        } else {
            null
        }

    /**
     * The group's pods that still run without being [recorded]. Valkey may have lost their records, and until the
     * reconciler has brought them back, a missing record does not mean that the server is gone.
     */
    fun unrecorded(
        groupId: GroupId,
        recorded: Set<UUID>,
    ): List<Pod> =
        listOf(groupId).filter { pod ->
            PodObservation.serverId(pod)?.let { it !in recorded } == true &&
                PodObservation.of(pod) !is PodObservation.Ended
        }

    /** The names of the nodes that take no new pods, because somebody is about to empty them. */
    fun cordonedNodes(): Set<String>

    /** The controller's volume claims in the game namespace (STATIC groups). */
    fun listVolumeClaims(): List<PersistentVolumeClaim>

    fun deleteVolumeClaim(name: String)

    /** The group label of the server's pod while the pod exists, also after its live record ended. */
    fun groupOfServerPod(serverId: UUID): GroupId?
}

@Component
class FabricPodGateway(
    private val client: KubernetesClient,
    private val settings: PodProperties,
) : PodGateway {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun create(pod: Pod) {
        try {
            pods().resource(pod).create()
        } catch (e: KubernetesClientException) {
            // A quota that changed meanwhile is a 409 too, but no pod exists then.
            if (e.status?.reason != ALREADY_EXISTS) throw e.asRefusal()
            log.info("Pod {} already exists", pod.metadata.name)
        }
    }

    override fun delete(
        podName: String,
        grace: Duration?,
    ) {
        val pod = pods().withName(podName)
        if (grace == null) pod.delete() else pod.withGracePeriod(grace.seconds).delete()
    }

    override fun setSafeToEvict(
        podName: String,
        safe: Boolean,
    ) {
        try {
            pods()
                .withName(podName)
                .patch(
                    PatchContext.of(PatchType.JSON_MERGE),
                    """{"metadata":{"annotations":{"${PodLabels.SAFE_TO_EVICT}":"$safe"}}}""",
                )
        } catch (e: KubernetesClientException) {
            // The pod may be gone already; it then needs no annotation.
            if (e.code != NOT_FOUND) throw e
        }
    }

    override fun ensureVolumeClaim(claim: PersistentVolumeClaim) {
        val claims = client.persistentVolumeClaims().inNamespace(settings.namespace)
        try {
            claims.resource(claim).serverSideApply()
        } catch (e: KubernetesClientException) {
            val refusal = e.asRefusal()
            if (refusal !is PodRefusedException || claims.withName(claim.metadata.name).get() == null) throw refusal
            log.warn("Volume claim {} stays as it is: {}", claim.metadata.name, refusal.message)
        }
    }

    override fun list(): List<Pod> = pods().withLabel(PodLabels.MANAGED_BY, PodLabels.CONTROLLER_NAME).list().items

    override fun listOf(groupId: GroupId): List<Pod> =
        pods()
            .withLabels(mapOf(PodLabels.MANAGED_BY to PodLabels.CONTROLLER_NAME, PodLabels.GROUP to groupId.value))
            .list()
            .items

    override fun cordonedNodes(): Set<String> =
        client
            .nodes()
            .withField("spec.unschedulable", "true")
            .list()
            .items
            .mapTo(HashSet()) { it.metadata.name }

    override fun listVolumeClaims(): List<PersistentVolumeClaim> =
        client
            .persistentVolumeClaims()
            .inNamespace(settings.namespace)
            .withLabel(PodLabels.MANAGED_BY, PodLabels.CONTROLLER_NAME)
            .list()
            .items

    override fun deleteVolumeClaim(name: String) {
        client
            .persistentVolumeClaims()
            .inNamespace(settings.namespace)
            .withName(name)
            .delete()
    }

    override fun groupOfServerPod(serverId: UUID): GroupId? =
        pods()
            .withLabel(PodLabels.SERVER_ID, serverId.toString())
            .list()
            .items
            .firstNotNullOfOrNull(PodObservation::groupId)

    private fun pods() = client.pods().inNamespace(settings.namespace)

    // Without a status the API server never answered, which says nothing about this pod.
    private fun KubernetesClientException.asRefusal(): RuntimeException =
        status?.message?.let { PodRefusedException(it, this, forGood = status.reason == INVALID) } ?: this

    private companion object {
        const val ALREADY_EXISTS = "AlreadyExists"
        const val INVALID = "Invalid"
        const val NOT_FOUND = 404
    }
}
