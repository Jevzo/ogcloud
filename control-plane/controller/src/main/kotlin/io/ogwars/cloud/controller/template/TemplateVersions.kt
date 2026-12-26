package io.ogwars.cloud.controller.template

import io.ogwars.cloud.contracts.internal.v1.ActiveTemplate
import io.ogwars.cloud.controller.kube.PodGateway
import io.ogwars.cloud.controller.kube.PodObservation
import io.ogwars.cloud.controller.readmodel.keepCurrent
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.common.IdGenerator
import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.ObjectStore
import io.ogwars.cloud.domain.store.ReadModelKind
import io.ogwars.cloud.domain.store.ReadModelStore
import io.ogwars.cloud.domain.store.ServerStateStore
import io.ogwars.cloud.domain.store.TemplateVersionStore
import io.ogwars.cloud.domain.store.UnsavedWorldStore
import io.ogwars.cloud.domain.template.TemplateKeys
import io.ogwars.cloud.domain.template.TemplateSource
import io.ogwars.cloud.domain.template.TemplateVersion
import io.ogwars.cloud.storage.SavedTemplates
import io.fabric8.kubernetes.client.KubernetesClientException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore

data class RegisteredVersion(
    val id: UUID,
    val promoted: Boolean,
)

/** Another save of the same group is still being looked at; the agent tries again. */
class SaveInProgressException(
    message: String,
) : RuntimeException(message)

/** The list was stored, but parts it names are not, as after a cleanup in the same moment; the agent sends them again. */
class PartsMissingException(
    message: String,
) : RuntimeException(message)

/**
 * Template versions are immutable (D-0042): a push adds one, STATIC groups start from it at once, and the API
 * promotes or rolls back. The active one is published for the gateway (D-0081).
 */
@Component
class TemplateVersions(
    private val servers: ServerStateStore,
    private val groups: GroupStore,
    private val templates: TemplateVersionStore,
    private val readModels: ReadModelStore,
    private val unsaved: UnsavedWorldStore,
    private val objects: ObjectStore,
    private val pods: PodGateway,
    private val ids: IdGenerator,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val saved = SavedTemplates(objects)

    /** The largest list and its parts take about 200 MB of memory while they are compared. */
    private val comparing = Semaphore(COMPARED_AT_ONCE, true)

    /** Whose saves are, so that one group's never keep the others' waiting. */
    private val compared = ConcurrentHashMap.newKeySet<GroupId>()

    /**
     * A template agent's finished upload; [serverId] comes from its authenticated session. A STATIC server pushes
     * after its server container stopped, when its live record may be gone, so its pod's labels name the group.
     * A retried registration returns the version it created the first time.
     */
    fun register(
        serverId: UUID,
        objectKey: String,
        sha256: String,
        sizeBytes: Long,
    ): RegisteredVersion {
        val groupId =
            servers.get(serverId)?.value?.groupId ?: pods.ofServer(serverId)?.let(PodObservation::groupId)
                ?: throw NoSuchElementException("Server $serverId has neither a record nor a pod")
        require(TemplateKeys.belongsTo(groupId, objectKey)) {
            "Uploads of $groupId must be named ${TemplateKeys.describe(groupId)}"
        }
        require(sizeBytes > 0) { "An upload must not be empty" }
        val group = groupOf(groupId) ?: throw NoSuchElementException("Group $groupId no longer exists")
        val known = templates.findByGroup(groupId).find { it.objectKey == objectKey }
        val version = known ?: pushed(serverId, groupId, objectKey, sha256, sizeBytes)
        val registered =
            when (known?.createdBy) {
                null -> add(group, version)

                // It was found in storage between its upload and this, which makes nothing active.
                RestoredTemplates.FOUND -> settle(group, version) {}

                else -> resume(group, version)
            }
        // What the group's volume held is stored now (D-0320), unless this save came late.
        if (isNewestSave(version)) unsaved.clear(groupId)
        return registered
    }

    /** Deleting a STATIC group stops its server, whose last save the group needs if somebody restores it. */
    private fun groupOf(id: GroupId): Group? =
        groups.find(id)?.value ?: groups.findDeleted().map { it.group.value }.find { it.id == id }

    private fun pushed(
        serverId: UUID,
        groupId: GroupId,
        objectKey: String,
        sha256: String,
        sizeBytes: Long,
    ): TemplateVersion {
        requireUploaded(objectKey, sizeBytes)
        val push =
            TemplateVersion(
                ids.next(),
                groupId,
                objectKey,
                sha256,
                sizeBytes,
                TemplateSource.PUSH,
                AGENT,
                clock.instant(),
            )
        if (!push.isInParts) return push
        if (!compared.add(groupId)) throw SaveInProgressException("Another save of $groupId is still being checked")
        try {
            comparing.acquire()
            try {
                return inParts(push, serverId)
            } finally {
                comparing.release()
            }
        } finally {
            compared.remove(groupId)
        }
    }

    /** What the list says of [version], a save of [serverId], once every part it names is there. */
    private fun inParts(
        version: TemplateVersion,
        serverId: UUID,
    ): TemplateVersion {
        val list = saved.read(version.objectKey, version.sha256).summary()
        // A cleanup that looked before this list was stored ends first; any later one sees it and spares its parts.
        templates.exclusively(version.groupId) {}
        val missing = saved.missingParts(version.groupId, list.parts)
        if (missing > 0) throw PartsMissingException("$missing parts of ${version.objectKey} are not stored")
        val unasked = list.background || endedOnItsOwn(serverId)
        return version.copy(
            sizeBytes = list.sizeBytes,
            source = if (unasked) TemplateSource.BACKGROUND else TemplateSource.PUSH,
        )
    }

    /** A crashing server's saves would push every version out that somebody could go back to (D-0342). */
    private fun endedOnItsOwn(serverId: UUID): Boolean =
        try {
            pods.ofServer(serverId)?.let(PodObservation::endedOnItsOwn) ?: false
        } catch (e: KubernetesClientException) {
            // Losing the save would be worse than keeping one version too many.
            log.warn("Cannot tell how server {} ended; its save counts as a version of its own", serverId, e)
            false
        }

    /**
     * Ids sort by when they were made (D-0064), and the gateway gives a save its own before the list is sent. So a regular
     * save whose registration took long never takes the place of the one its server made when it stopped.
     */
    private fun isNewestSave(version: TemplateVersion): Boolean =
        templates.findByGroup(version.groupId).none { it.isSave && it.objectKey > version.objectKey }

    /** The pod only says that it uploaded something, and a STATIC group would start from it at once. */
    private fun requireUploaded(
        objectKey: String,
        sizeBytes: Long,
    ) {
        val stored = requireNotNull(objects.head(objectKey)) { "There is no upload at $objectKey" }
        require(stored.sizeBytes == sizeBytes) {
            "The upload at $objectKey has ${stored.sizeBytes} bytes, not the $sizeBytes it was announced with"
        }
    }

    /** The version an earlier attempt of the import job [jobId] added; null if it did not get that far. */
    fun imported(
        group: Group,
        jobId: UUID,
    ): RegisteredVersion? = templates.find(jobId)?.let { resume(group, it) }

    /** [version] is there already, but the attempt that added it may not have got to publishing it. */
    private fun resume(
        group: Group,
        version: TemplateVersion,
    ): RegisteredVersion {
        val promoted = group.activeTemplateVersionId == version.id
        if (promoted) publishActive(group.id)
        return RegisteredVersion(version.id, promoted)
    }

    /** STATIC groups start from every new version but a save that came late; DYNAMIC groups wait for a promote (D-0042). */
    fun add(
        group: Group,
        version: TemplateVersion,
    ): RegisteredVersion = settle(group, version) { templates.add(version) }

    private fun settle(
        group: Group,
        version: TemplateVersion,
        store: () -> Unit,
    ): RegisteredVersion {
        val promoted =
            templates.exclusively(group.id) {
                store()
                val starts = group.type == GroupType.STATIC && (!version.isSave || isNewestSave(version))
                if (starts) groups.promoteTemplate(group.id, version.id)
                starts
            }
        if (promoted) publishActive(group.id)
        return RegisteredVersion(version.id, promoted)
    }

    /** Writes the read model from which the gateway tells pods what [groupId] starts from now; none once it is gone. */
    fun publishActive(groupId: GroupId) =
        readModels.keepCurrent(ReadModelKind.ACTIVE_TEMPLATE, groupId.value) {
            groups.find(groupId)?.let { activeOf(it.value).toByteArray() }
        }

    /** Without a template it names no object, so a missing read model means an outage, not an empty world (D-0122). */
    private fun activeOf(group: Group): ActiveTemplate {
        val active = ActiveTemplate.newBuilder().setGroupId(group.id.value)
        group.activeTemplateVersionId?.let(templates::find)?.let { version ->
            active
                .setObjectKey(version.objectKey)
                .setSha256(version.sha256)
            if (!version.isInParts) active.setSizeBytes(version.sizeBytes)
        }
        return active.build()
    }

    private companion object {
        val AGENT = Actor.system("template-agent")
        const val COMPARED_AT_ONCE = 2
    }
}
