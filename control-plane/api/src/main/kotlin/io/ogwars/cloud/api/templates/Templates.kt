package io.ogwars.cloud.api.templates

import io.ogwars.cloud.api.events.Announcements
import io.ogwars.cloud.api.web.Uploads
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.common.IdGenerator
import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.ObjectStore
import io.ogwars.cloud.domain.store.TemplateVersionStore
import io.ogwars.cloud.domain.template.TemplateKeys
import io.ogwars.cloud.domain.template.TemplateSource
import io.ogwars.cloud.domain.template.TemplateVersion
import io.ogwars.cloud.storage.SavedTemplates
import org.springframework.stereotype.Service
import java.io.InputStream
import java.io.OutputStream
import java.time.Clock
import java.util.UUID

/** Template versions (D-0042): uploads stream into object storage, promotions change the group (D-0103). */
@Service
class Templates(
    private val groups: GroupStore,
    private val templates: TemplateVersionStore,
    private val objects: ObjectStore,
    private val uploads: Uploads,
    private val properties: TemplateProperties,
    private val announcements: Announcements,
    private val ids: IdGenerator,
    private val clock: Clock,
) {
    private val saved = SavedTemplates(objects)

    /** Newest first, with the group so callers can tell the active one. */
    fun list(groupId: GroupId): Pair<Group, List<TemplateVersion>> =
        group(groupId) to templates.findByGroup(groupId).sortedByDescending(TemplateVersion::createdAt)

    /** Streams the archive into storage while hashing it; [declaredLength] is -1 when the client sent none. */
    fun upload(
        actor: Actor,
        groupId: GroupId,
        body: InputStream,
        declaredLength: Long,
    ): TemplateVersion {
        val group = group(groupId)
        val id = ids.next()
        val key = TemplateKeys.of(groupId, id)
        val stored = uploads.store(key, UploadType.TEMPLATE, body, declaredLength, properties)
        val version =
            TemplateVersion(
                id,
                groupId,
                key,
                stored.sha256,
                stored.sizeBytes,
                TemplateSource.UPLOAD,
                actor,
                clock.instant(),
            )
        templates.add(version)
        // STATIC groups start from every new version; DYNAMIC groups wait for a promote (D-0042).
        if (group.type == GroupType.STATIC) promote(actor, groupId, id)
        return version
    }

    /** The version's `.tar.gz`, put together on the way out for one that a server saved in parts (D-0323). */
    fun download(
        version: TemplateVersion,
        target: OutputStream,
    ) = if (version.isInParts) saved.writeArchive(version, target) else objects.download(version.objectKey, target)

    /** Promotes a version, or rolls back to an older one. */
    fun promote(
        actor: Actor,
        groupId: GroupId,
        versionId: UUID,
    ): TemplateVersion {
        val version = version(group(groupId).id, versionId)
        groups.promoteTemplate(groupId, versionId)
        announcements.group(actor, groupId)
        return version
    }

    fun delete(
        groupId: GroupId,
        versionId: UUID,
    ) {
        val version = version(groupId, versionId)
        // The store refuses the active version; the object goes only once the row has. Parts go in the cleanup.
        templates.delete(versionId)
        objects.delete(version.objectKey)
    }

    private fun group(groupId: GroupId): Group =
        groups.find(groupId)?.value ?: throw NoSuchElementException("Group $groupId does not exist")

    fun version(versionId: UUID): TemplateVersion =
        templates.find(versionId) ?: throw NoSuchElementException("There is no template version $versionId")

    fun version(
        groupId: GroupId,
        versionId: UUID,
    ): TemplateVersion =
        templates.find(versionId)?.takeIf { it.groupId == groupId }
            ?: throw NoSuchElementException("Group $groupId has no template version $versionId")
}
