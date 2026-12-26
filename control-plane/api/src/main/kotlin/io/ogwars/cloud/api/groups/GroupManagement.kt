package io.ogwars.cloud.api.groups

import io.ogwars.cloud.api.events.Announcements
import io.ogwars.cloud.api.jobs.JobManagement
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.common.KubernetesQuantity
import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupLimits
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.ImageOverride
import io.ogwars.cloud.domain.group.JvmFlags
import io.ogwars.cloud.domain.job.Job
import io.ogwars.cloud.domain.job.JobKinds
import io.ogwars.cloud.domain.runtime.ProfileRole
import io.ogwars.cloud.domain.runtime.RuntimeProfile
import io.ogwars.cloud.domain.store.ConflictException
import io.ogwars.cloud.domain.store.DeletedGroup
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.Revisioned
import io.ogwars.cloud.domain.store.retryOnStale
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock

/** `ogcloud.groups.*` */
@ConfigurationProperties("ogcloud.groups")
data class GroupProperties(
    /** Custom server images must start with one of these; the controller enforces the same list. */
    val allowedImagePrefixes: List<String> = emptyList(),
    /** The Secrets such an image may be pulled with, enforced by the controller too. */
    val allowedPullSecrets: Set<String> = emptySet(),
) {
    init {
        ImageOverride.checkPrefixes(allowedImagePrefixes)
    }
}

/** Groups: committed to PostgreSQL, then announced for the controller's read models (D-0100). */
@Service
class GroupManagement(
    private val groups: GroupStore,
    private val jobs: JobManagement,
    private val announcements: Announcements,
    private val properties: GroupProperties,
    private val transactions: TransactionTemplate,
    private val clock: Clock,
) {
    fun list(): List<Revisioned<Group>> = groups.findAll()

    fun deleted(): List<DeletedGroup> = groups.findDeleted()

    fun get(id: GroupId): Revisioned<Group> =
        groups.find(id) ?: throw NoSuchElementException("Group $id does not exist")

    fun create(
        actor: Actor,
        id: GroupId,
        type: GroupType,
        settings: GroupSettings,
    ): Revisioned<Group> {
        require(id.value !in RESERVED_IDS) { "'$id' is taken by a page of the dashboard; choose another id" }
        val group = validated(settings.toGroup(id, type, activeTemplateVersionId = null))
        groups.create(group)
        announcements.group(actor, id)
        return get(id)
    }

    fun update(
        actor: Actor,
        id: GroupId,
        expectedVersion: Long,
        settings: GroupSettings,
    ): Revisioned<Group> {
        val current = get(id).value
        // Templates are promoted by their own endpoints, never through settings.
        groups.update(expectedVersion, validated(settings.toGroup(id, current.type, current.activeTemplateVersionId)))
        announcements.group(actor, id)
        return get(id)
    }

    /**
     * Turns only a group's maintenance on or off (D-0132, D-0331). Its other settings are not checked again, so a
     * group saved under older rules can still be closed and opened, and other edits meanwhile stay.
     */
    fun setMaintenance(
        actor: Actor,
        id: GroupId,
        enabled: Boolean,
    ): Revisioned<Group> {
        retryOnStale(MAINTENANCE_ATTEMPTS) {
            val current = get(id)
            if (current.value.maintenance != enabled) {
                groups.update(current.revision, current.value.copy(maintenance = enabled))
                announcements.group(actor, id)
            }
        } ?: throw ConflictException("Group $id kept changing; try again")
        return get(id)
    }

    /**
     * Soft-deletes the group (restorable until its purge, D-0043) and starts the job that stops its servers; both
     * commit together. The network's default group cannot go.
     */
    fun delete(
        actor: Actor,
        id: GroupId,
    ): Job {
        val job =
            checkNotNull(
                transactions.execute {
                    if (!groups.softDelete(
                            id,
                            clock.instant(),
                        )
                    ) {
                        throw NoSuchElementException("Group $id does not exist")
                    }
                    jobs.create(actor, JobKinds.GROUP_DELETE, mapOf(JobKinds.GROUP_ID to id.value))
                },
            )
        announcements.group(actor, id, deleted = true)
        return jobs.announce(actor, job)
    }

    fun restore(
        actor: Actor,
        id: GroupId,
    ): Revisioned<Group> {
        if (!groups.restore(id)) throw NoSuchElementException("No deleted group $id")
        announcements.group(actor, id)
        return get(id)
    }

    /** Replaces every server of the group; like v1, only while the group is in maintenance. */
    fun restart(
        actor: Actor,
        id: GroupId,
        batchSize: Int?,
    ): Job {
        if (!get(
                id,
            ).value.maintenance
        ) {
            throw ConflictException("Turn on maintenance for group $id before restarting it")
        }
        return jobs.start(actor, JobKinds.GROUP_RESTART, mapOf(JobKinds.GROUP_ID to id.value) + batchPayload(batchSize))
    }

    private fun validated(group: Group): Group {
        val profile =
            RuntimeProfile.find(group.profileId)
                ?: throw IllegalArgumentException("Unknown runtime profile '${group.profileId}'")
        require((group.type == GroupType.PROXY) == (profile.role == ProfileRole.PROXY)) {
            "A ${group.type} group cannot run the ${profile.role} profile ${profile.id}"
        }
        group.imageOverride?.let { override ->
            require(override.isAllowed(properties.allowedImagePrefixes)) {
                "Image ${override.image} is not allowed; allowed prefixes: ${properties.allowedImagePrefixes}"
            }
            require(override.pullSecretRef == null || override.pullSecretRef in properties.allowedPullSecrets) {
                "Pull secret ${override.pullSecretRef} is not allowed; allowed secrets: ${properties.allowedPullSecrets}"
            }
        }
        GroupLimits.check(group)
        JvmFlags.check(group.jvmFlags)
        val memoryLimit = checkResources(group)
        // Stored groups below a minimum still load; only new settings must meet it (D-0177).
        profile.minimumMemoryBytes?.let { minimum ->
            require(memoryLimit >= minimum) {
                val platform = profile.platform.name.lowercase()
                "A $platform group needs a memoryLimit of at least ${KubernetesQuantity.format(minimum)}"
            }
        }
        return group
    }

    /**
     * Refuses what Kubernetes would, since such a group saves without a word and its servers never start (D-0301).
     * Returns the memory limit in bytes.
     */
    private fun checkResources(group: Group): Long {
        val resources = group.resources
        val memoryLimit = bytes("memoryLimit", resources.memoryLimit)
        require(bytes("memoryRequest", resources.memoryRequest) <= memoryLimit) {
            "memoryRequest must not exceed memoryLimit"
        }
        val cpuRequest = millicores("cpuRequest", resources.cpuRequest)
        resources.cpuLimit?.let { limit ->
            require(cpuRequest <= millicores("cpuLimit", limit)) { "cpuRequest must not exceed cpuLimit" }
        }
        group.storageSize?.let { size ->
            require(bytes("storageSize", size) > 0) { "storageSize must be more than zero" }
        }
        return memoryLimit
    }

    private fun bytes(
        field: String,
        quantity: String,
    ): Long =
        requireNotNull(KubernetesQuantity.bytes(quantity)) { "$field '$quantity' is not a size such as 512Mi or 10Gi" }

    private fun millicores(
        field: String,
        quantity: String,
    ): Long =
        requireNotNull(KubernetesQuantity.millicores(quantity)) {
            "$field '$quantity' is not a CPU amount such as 500m or 2"
        }

    private companion object {
        const val MAINTENANCE_ATTEMPTS = 3

        /** `/groups/deleted` and `/groups/new` lead elsewhere, so nobody could open these groups. */
        val RESERVED_IDS = setOf("deleted", "new")
    }
}

/** The optional batch size of a restart job; must be positive. */
fun batchPayload(batchSize: Int?): Map<String, String> {
    require(batchSize == null || batchSize > 0) { "batchSize must be positive" }
    return batchSize?.let { mapOf(JobKinds.BATCH_SIZE to it.toString()) }.orEmpty()
}
