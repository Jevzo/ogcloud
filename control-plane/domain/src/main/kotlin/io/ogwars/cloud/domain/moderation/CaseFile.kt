package io.ogwars.cloud.domain.moderation

import io.ogwars.cloud.domain.punishment.Moderator
import java.time.Instant
import java.util.UUID

/** A picture or a video that shows what a case is about; the file itself is in object storage (D-0363). */
data class CaseFile(
    val id: UUID,
    val caseId: UUID,
    /** As it was called where it came from; says nothing about what it is. */
    val name: String,
    val type: CaseFileType,
    val sizeBytes: Long,
    val addedBy: Moderator,
    val addedAt: Instant,
) {
    val objectKey: String get() = keyOf(caseId, id)

    companion object {
        const val MAX_NAME_LENGTH = 200

        /** Refuses a name nobody could read, before the file is stored. */
        fun requireValidName(name: String) =
            require(name.isNotBlank() && name.length <= MAX_NAME_LENGTH && name.none(Char::isISOControl)) {
                "A file's name has 1 to $MAX_NAME_LENGTH characters in one line"
            }

        fun keyOf(
            caseId: UUID,
            id: UUID,
        ) = "${keysOf(caseId)}$id"

        /** Which file is stored under [key]; null for what is none. */
        fun idOf(key: String): UUID? = runCatching { UUID.fromString(key.substringAfterLast('/')) }.getOrNull()

        fun keysOf(caseId: UUID) = "${CaseFileObjects.PREFIX}$caseId/"
    }
}

/** What every browser shows by itself. [mediaType] is what it is told, whatever the file came as. */
enum class CaseFileType(
    val mediaType: String,
    private val starts: (ByteArray) -> Boolean,
) {
    PNG("image/png", { it.has(0, "\u0089PNG\r\n\u001a\n") }),
    JPEG("image/jpeg", { it.has(0, "\u00ff\u00d8\u00ff") }),
    WEBP("image/webp", { it.has(0, "RIFF") && it.has(RIFF_KIND, "WEBP") }),
    MP4("video/mp4", { head -> head.has(BOX_KIND, "ftyp") && NOT_MP4.none { head.has(BOX_BRAND, it) } }),

    /** Named in the header; Matroska, which starts alike, is not for browsers. */
    WEBM("video/webm", { it.has(0, "\u001aE\u00df\u00a3") && it.text().contains("webm") }),
    ;

    companion object {
        /** How much of a file's beginning [of] needs. */
        const val HEAD_BYTES = 64

        /** What a file that begins with [head] is; null for anything else, whatever its name says. */
        fun of(head: ByteArray): CaseFileType? = entries.find { it.starts(head) }
    }
}

private const val RIFF_KIND = 8
private const val BOX_KIND = 4
private const val BOX_BRAND = 8

/** Apple's photos and films, AVIF pictures and sound alone come in the same box as MP4. */
private val NOT_MP4 = listOf("hei", "hev", "mif1", "msf1", "avi", "qt  ", "M4A", "M4B")

private fun ByteArray.text() = String(this, Charsets.ISO_8859_1)

private fun ByteArray.has(
    at: Int,
    mark: String,
) = text().startsWith(mark, at)
