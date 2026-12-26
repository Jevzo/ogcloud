package io.ogwars.cloud.domain.template

import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.group.GroupId
import java.time.Instant
import java.util.UUID

enum class TemplateSource {
    UPLOAD,

    /** Pushed back from a running server (D-0042). */
    PUSH,

    /**
     * A STATIC server's save nobody asked for: while it ran (D-0323), or after it had ended by itself (D-0342). Only a
     * group's newest one is kept.
     */
    BACKGROUND,

    /** Built from an imported modpack. */
    IMPORT,
}

/** An immutable template in object storage: an archive, or saved in parts (D-0323). */
data class TemplateVersion(
    val id: UUID,
    val groupId: GroupId,
    /** The archive, or the list of the parts. */
    val objectKey: String,
    /** The hash of the object at [objectKey]. */
    val sha256: String,
    /** How large the archive is, or the files the parts make. */
    val sizeBytes: Long,
    val source: TemplateSource,
    val createdBy: Actor,
    val createdAt: Instant,
) {
    val isInParts: Boolean get() = objectKey.endsWith(TemplateObjects.MANIFEST_SUFFIX)

    /** A server's own files, which nobody made. */
    val isSave: Boolean get() = source == TemplateSource.PUSH || source == TemplateSource.BACKGROUND

    init {
        require(SHA256.matches(sha256)) { "sha256 must be 64 lowercase hex characters" }
        require(sizeBytes >= 0) { "sizeBytes must not be negative" }
    }

    private companion object {
        val SHA256 = Regex("^[0-9a-f]{64}$")
    }
}
