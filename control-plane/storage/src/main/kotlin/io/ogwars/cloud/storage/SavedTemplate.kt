package io.ogwars.cloud.storage

import io.ogwars.cloud.contracts.internal.v1.TemplateManifest
import io.ogwars.cloud.domain.template.TemplateObjects
import com.google.protobuf.InvalidProtocolBufferException

data class SavedFile(
    val path: String,
    val sizeBytes: Long,
)

data class SavedPart(
    val sha256: String,
    val sizeBytes: Int,
)

/**
 * A template saved in parts (D-0323): its files, one after the other, are one long content, and its parts are the pieces
 * of that. What is made of it is a server's directory, so nothing in it may lead out of there; the rest matches what the
 * agent that wrote it and the loader check.
 */
data class SavedTemplate(
    val files: List<SavedFile>,
    val parts: List<SavedPart>,
    val emptyDirectories: List<String>,
    val background: Boolean,
) {
    val sizeBytes: Long get() = parts.sumOf { it.sizeBytes.toLong() }

    init {
        require(parts.all { it.sizeBytes in 1..TemplateObjects.PART_BYTES }) { "A part has an impossible size" }
        val left =
            files.fold(sizeBytes) { left, file ->
                require(file.sizeBytes in 0..left) { "${file.path} is larger than its parts" }
                left - file.sizeBytes
            }
        require(left == 0L) { "The parts hold $left bytes more than the files" }
        val paths = files.map { it.path }
        val names = paths.toSet()
        require(names.size == paths.size) { "A file is named twice" }
        (paths + emptyDirectories).forEach { path ->
            require(isInside(path)) { "$path does not lie in a server's directory" }
            require(parentsOf(path).none { it in names }) { "$path lies in a file" }
        }
        require(emptyDirectories.none { it in names }) { "A directory is a file as well" }
    }

    companion object {
        /** Throws [IllegalArgumentException] when no server can be made of [content]. */
        fun parse(content: ByteArray): SavedTemplate {
            val manifest =
                try {
                    TemplateManifest.parseFrom(content)
                } catch (e: InvalidProtocolBufferException) {
                    throw IllegalArgumentException("Not a template's list of parts", e)
                }
            return SavedTemplate(
                manifest.filesList.map { SavedFile(it.path, it.sizeBytes) },
                manifest.partsList.map { SavedPart(it.sha256.toByteArray().toHexString(), it.sizeBytes) },
                manifest.emptyDirectoriesList.toList(),
                manifest.background,
            )
        }

        private fun isInside(path: String): Boolean {
            val names = path.split('/')
            return names.none { it.isEmpty() || it == "." || it == ".." } &&
                names.first() != TemplateObjects.STATE_DIRECTORY
        }

        private fun parentsOf(path: String): Sequence<String> = generateSequence(path.parent()) { it.parent() }

        private fun String.parent(): String? = substringBeforeLast('/', "").ifEmpty { null }
    }
}
