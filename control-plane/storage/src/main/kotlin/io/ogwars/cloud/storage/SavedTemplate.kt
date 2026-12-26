package io.ogwars.cloud.storage

import io.ogwars.cloud.contracts.internal.v1.TemplateFile
import io.ogwars.cloud.contracts.internal.v1.TemplateManifest
import io.ogwars.cloud.contracts.internal.v1.TemplatePart
import io.ogwars.cloud.domain.template.TemplateObjects
import com.google.protobuf.ByteString
import com.google.protobuf.CodedInputStream
import com.google.protobuf.WireFormat
import java.io.IOException
import java.util.zip.GZIPInputStream

/** What a list of parts says, one after the other. */
sealed interface SavedEntry

data class SavedFile(
    val path: String,
    val sizeBytes: Long,
) : SavedEntry

data class SavedPart(
    val sum: PartSum,
    val sizeBytes: Int,
) : SavedEntry

/** A directory without a file in it. */
data class SavedDirectory(
    val path: String,
) : SavedEntry

/** Whether the server ran while it was saved. */
data class SavedInBackground(
    val background: Boolean,
) : SavedEntry

/** What a list says as a whole. */
class SavedSummary(
    val parts: Set<PartSum>,
    val sizeBytes: Long,
    val background: Boolean,
)

/**
 * A template saved in parts (D-0323), as its list is stored: its files, one after the other, are one long content, and its
 * parts are the pieces of that. Any plugin can upload a list, so it is read entry by entry and never kept as a whole.
 */
class SavedTemplate(
    private val stored: ByteArray,
) {
    /** The version's hash. */
    val sha256: String = sha256Of(stored)

    /**
     * Goes through the list; throws [IllegalArgumentException] where no server can be made of it. Only names that clash
     * are left to the loader, which refuses them.
     */
    fun entries(): Sequence<SavedEntry> =
        sequence {
            val list = opened()
            val checks = Checks()
            while (true) {
                val entry = reading { list.next() } ?: break
                checks.pass(entry)
                yield(entry)
            }
            checks.finish()
        }

    fun summary(): SavedSummary {
        val parts = HashSet<PartSum>()
        var sizeBytes = 0L
        var background = false
        entries().forEach { entry ->
            when (entry) {
                is SavedPart -> {
                    parts += entry.sum
                    sizeBytes += entry.sizeBytes
                }

                is SavedInBackground -> {
                    background = entry.background
                }

                is SavedFile, is SavedDirectory -> {}
            }
        }
        return SavedSummary(parts, sizeBytes, background)
    }

    private fun opened(): CodedInputStream =
        reading { CodedInputStream.newInstance(GZIPInputStream(stored.inputStream())) }
            .apply { setSizeLimit(TemplateObjects.MAX_UNPACKED_MANIFEST_BYTES) }

    private fun CodedInputStream.next(): SavedEntry? =
        when (val tag = readTag()) {
            END -> {
                null
            }

            FILE -> {
                TemplateFile.parseFrom(content()).let { SavedFile(it.path, it.sizeBytes) }
            }

            PART -> {
                TemplatePart
                    .parseFrom(
                        content(),
                    ).let { SavedPart(PartSum.of(it.sha256.toByteArray()), it.sizeBytes) }
            }

            DIRECTORY -> {
                SavedDirectory(text())
            }

            BACKGROUND -> {
                SavedInBackground(readBool())
            }

            else -> {
                throw IllegalArgumentException("The list has a field ${WireFormat.getTagFieldNumber(tag)}")
            }
        }

    /** Its length comes first and may be a lie, so it is checked before anything is made of it. */
    private fun CodedInputStream.content(): ByteArray {
        val length = readRawVarint32()
        require(length in 0..MAX_ENTRY_BYTES) { "An entry of the list has $length bytes" }
        return readRawBytes(length)
    }

    private fun CodedInputStream.text(): String {
        val content = ByteString.copyFrom(content())
        require(content.isValidUtf8) { "A name in the list is no text" }
        return content.toStringUtf8()
    }

    private inline fun <T> reading(read: () -> T): T =
        try {
            read()
        } catch (e: IOException) {
            throw IllegalArgumentException("Not a template's list of parts", e)
        }

    /** What must hold for each entry and for all together; the agent that wrote the list and the loader check the same. */
    private class Checks {
        private var files = 0
        private var parts = 0
        private var fileBytes = 0L
        private var partBytes = 0L

        fun pass(entry: SavedEntry) {
            when (entry) {
                is SavedFile -> {
                    path(entry.path)
                    // Together with what came before, so that no sum runs over.
                    require(entry.sizeBytes in 0..MAX_BYTES - fileBytes) { "${entry.path} has an impossible size" }
                    fileBytes += entry.sizeBytes
                }

                is SavedPart -> {
                    require(entry.sizeBytes in 1..TemplateObjects.PART_BYTES) { "A part has an impossible size" }
                    require(++parts <= TemplateObjects.MAX_PARTS) { "The list names too many parts" }
                    partBytes += entry.sizeBytes
                }

                is SavedDirectory -> {
                    path(entry.path)
                }

                is SavedInBackground -> {}
            }
        }

        fun finish() = require(fileBytes == partBytes) { "The files hold $fileBytes bytes and the parts $partBytes" }

        /** A server's directory is made of it, so nothing in it may lead out of there. */
        private fun path(path: String) {
            require(++files <= TemplateObjects.MAX_FILES) { "The list names too many files" }
            require(
                path.encodeToByteArray().size <= TemplateObjects.MAX_PATH_BYTES,
            ) { "A path in the list is too long" }
            val names = path.split('/')
            require(
                names.none { it.isEmpty() || it == "." || it == ".." } &&
                    names.first() != TemplateObjects.STATE_DIRECTORY,
            ) {
                "$path does not lie in a server's directory"
            }
        }
    }

    private companion object {
        const val END = 0
        const val FILE = (TemplateManifest.FILES_FIELD_NUMBER shl 3) or WireFormat.WIRETYPE_LENGTH_DELIMITED
        const val PART = (TemplateManifest.PARTS_FIELD_NUMBER shl 3) or WireFormat.WIRETYPE_LENGTH_DELIMITED
        const val DIRECTORY =
            (TemplateManifest.EMPTY_DIRECTORIES_FIELD_NUMBER shl 3) or WireFormat.WIRETYPE_LENGTH_DELIMITED
        const val BACKGROUND = (TemplateManifest.BACKGROUND_FIELD_NUMBER shl 3) or WireFormat.WIRETYPE_VARINT

        /** A path, and little else. */
        const val MAX_ENTRY_BYTES = TemplateObjects.MAX_PATH_BYTES + 64
        const val MAX_BYTES = TemplateObjects.MAX_PARTS.toLong() * TemplateObjects.PART_BYTES
    }
}
