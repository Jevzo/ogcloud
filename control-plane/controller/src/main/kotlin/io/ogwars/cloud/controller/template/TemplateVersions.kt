package io.ogwars.cloud.controller.template

import io.ogwars.cloud.contracts.internal.v1.ActiveTemplate
import io.ogwars.cloud.controller.kube.PodGateway
import io.ogwars.cloud.controller.readmodel.ReadModelWrite
import io.ogwars.cloud.controller.readmodel.write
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
import io.ogwars.cloud.domain.template.TemplatePromotion
import io.ogwars.cloud.domain.template.TemplateSource
import io.ogwars.cloud.domain.template.TemplateVersion
import io.ogwars.cloud.storage.SavedTemplates
import org.springframework.stereotype.Component
import java.time.Clock
import java.util.UUID
import java.util.concurrent.Semaphore

data class RegisteredVersion(
    val id: UUID,
    val promoted: Boolean,
)

/** The list was stored, but parts it names are not, as after a cleanup in the same moment; the agent sends them again. */
class PartsMissingException(
    message: String,
) : RuntimeException(message)

/**
 * Template versions are immutable (D-0042): a push adds one, STATIC groups start from it at once, and the API
 * promotes or rolls back DYNAMIC groups by changing the group. The active one is published for the gateway (D-0081).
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
    private val promotion = TemplatePromotion(groups)
    private val saved = SavedTemplates(objects)

    /** The list and the parts of a world of a terabyte take about 100 MB of memory while they are compared. */
    private val comparing = Semaphore(COMPARED_AT_ONCE, true)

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
            servers.get(serverId)?.value?.groupId ?: pods.groupOfServerPod(serverId)
                ?: throw NoSuchElementException("Server $serverId has neither a record nor a pod")
        require(TemplateKeys.belongsTo(groupId, objectKey)) {
            "Uploads of $groupId must be named ${TemplateKeys.describe(groupId)}"
        }
        require(sizeBytes > 0) { "An upload must not be empty" }
        val group = groups.find(groupId)?.value ?: throw NoSuchElementException("Group $groupId no longer exists")
        val known = templates.findByGroup(groupId).find { it.objectKey == objectKey }
        val registered =
            if (known != null) {
                resume(group, known)
            } else {
                requireUploaded(objectKey, sizeBytes)
                val archive =
                    TemplateVersion(
                        ids.next(),
                        group.id,
                        objectKey,
                        sha256,
                        sizeBytes,
                        TemplateSource.PUSH,
                        AGENT,
                        clock.instant(),
                    )
                add(group, if (archive.isInParts) inParts(archive) else archive)
            }
        // What the group's volume held is stored now (D-0320).
        unsaved.clear(groupId)
        return registered
    }

    /** What the list says of [version], once every part it names is there. */
    private fun inParts(version: TemplateVersion): TemplateVersion {
        comparing.acquire()
        try {
            val template = saved.read(version.objectKey, version.sha256)
            // A cleanup that looked before this list was stored ends first; any later one sees it and spares its parts.
            templates.exclusively(version.groupId) {}
            val missing = saved.missingParts(version.groupId, template)
            if (missing > 0) throw PartsMissingException("$missing parts of ${version.objectKey} are not stored")
            return version.copy(
                sizeBytes = template.sizeBytes,
                source = if (template.background) TemplateSource.BACKGROUND else TemplateSource.PUSH,
            )
        } finally {
            comparing.release()
        }
    }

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

    /**
     * [version] is there already, and is promoted now if the attempt that added it did not get to it. A version that came
     * after it stays: a STATIC server's push holds newer world data (D-0123).
     */
    private fun resume(
        group: Group,
        version: TemplateVersion,
    ): RegisteredVersion {
        if (group.activeTemplateVersionId == version.id) return RegisteredVersion(version.id, true)
        val newest = templates.findByGroup(group.id).maxBy { it.createdAt }
        return if (newest.id == version.id) activate(group, version.id) else RegisteredVersion(version.id, false)
    }

    /** STATIC groups start from every new version; DYNAMIC groups wait for a promote (D-0042). */
    fun add(
        group: Group,
        version: TemplateVersion,
    ): RegisteredVersion {
        templates.add(version)
        return activate(group, version.id)
    }

    private fun activate(
        group: Group,
        versionId: UUID,
    ): RegisteredVersion {
        val promoted = group.type == GroupType.STATIC
        if (promoted) promote(group.id, versionId)
        return RegisteredVersion(versionId, promoted)
    }

    /** Makes [versionId] the group's active template and republishes it. */
    fun promote(
        groupId: GroupId,
        versionId: UUID,
    ) = publishActive(promotion.promote(groupId, versionId))

    /**
     * Writes the read model the gateway serves pods from. A group without a template gets one without an object
     * key, so a missing read model means an outage rather than an empty world (D-0122).
     */
    fun publishActive(
        group: Group,
        how: ReadModelWrite = ReadModelWrite.Overwrite,
    ) {
        val active = ActiveTemplate.newBuilder().setGroupId(group.id.value)
        group.activeTemplateVersionId?.let(templates::find)?.let { version ->
            active
                .setObjectKey(version.objectKey)
                .setSha256(version.sha256)
            if (!version.isInParts) active.setSizeBytes(version.sizeBytes)
        }
        readModels.write(ReadModelKind.ACTIVE_TEMPLATE, group.id.value, active.build().toByteArray(), how)
    }

    private companion object {
        val AGENT = Actor.system("template-agent")
        const val COMPARED_AT_ONCE = 2
    }
}
