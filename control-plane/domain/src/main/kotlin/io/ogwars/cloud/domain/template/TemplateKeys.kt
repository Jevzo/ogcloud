package io.ogwars.cloud.domain.template

import io.ogwars.cloud.domain.group.GroupId
import java.util.UUID

/** Where templates live in object storage; the API and the gateway's agents follow the same layout (D-0081, D-0323). */
object TemplateKeys {
    /** Every version starts with this. */
    const val PREFIX = TemplateObjects.PREFIX

    /** There while a restore's versions still have to be compared with the database's (D-0336). */
    const val RESTORED_MARK = TemplateObjects.RESTORED_MARK

    /** There once they were compared in the cluster restored as [restoredAs]. */
    fun comparedMark(restoredAs: String): String = "restored/compared/$restoredAs"

    /** What starts the marks of lost versions that their groups stay on, since their volumes hold them. */
    const val LOST_PREFIX = "restored/lost/"

    fun lostMark(versionId: UUID): String = "$LOST_PREFIX$versionId"

    private const val ARCHIVE = TemplateObjects.ARCHIVE_SUFFIX
    private const val MANIFEST = TemplateObjects.MANIFEST_SUFFIX
    private const val UUID_TEXT = "[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"

    /** An archive's key. */
    fun of(
        groupId: GroupId,
        id: UUID,
    ): String = "${versionsOf(groupId)}$id$ARCHIVE"

    /** What all versions of a group start with. */
    fun versionsOf(groupId: GroupId): String = "$PREFIX${groupId.value}/"

    /** No dot segments or extra slashes, so a version can never point into another group's prefix. */
    fun belongsTo(
        groupId: GroupId,
        key: String,
    ): Boolean {
        val suffixes = listOf(ARCHIVE, MANIFEST).joinToString("|", transform = Regex::escape)
        return Regex("${Regex.escape(versionsOf(groupId))}$UUID_TEXT($suffixes)").matches(key)
    }

    /** The id in the name of a version's object or of its mark. */
    fun idIn(key: String): UUID = UUID.fromString(key.substringAfterLast('/').substringBefore('.'))

    fun describe(groupId: GroupId): String = "${versionsOf(groupId)}<uuid>$ARCHIVE or $MANIFEST"

    /** Where the parts of a group's versions are, each under the SHA-256 of its content. */
    fun partsOf(groupId: GroupId): String = "${TemplateObjects.PARTS_PREFIX}${groupId.value}/"
}
