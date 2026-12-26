package io.ogwars.cloud.storage

import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.store.ObjectStore
import io.ogwars.cloud.domain.template.TemplateKeys
import io.ogwars.cloud.domain.template.TemplateObjects
import io.ogwars.cloud.domain.template.TemplateVersion
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/** A version's list as it is stored: [sha256] is the version's hash. */
data class StoredList(
    val sha256: String,
    val template: SavedTemplate,
)

/** Reads templates that game servers' agents saved in parts (D-0323). */
class SavedTemplates(
    private val objects: ObjectStore,
) {
    /** The list at [objectKey]; throws [IllegalArgumentException] when it is unusable. */
    fun listAt(objectKey: String): StoredList {
        val content = download(objectKey, TemplateObjects.MAX_MANIFEST_BYTES)
        return StoredList(sha256Of(content), SavedTemplate.parse(content))
    }

    /** As [listAt], for the list that is to have the hash [sha256]. */
    fun read(
        objectKey: String,
        sha256: String,
    ): SavedTemplate {
        val stored = listAt(objectKey)
        require(stored.sha256 == sha256) { "$objectKey does not have the hash $sha256" }
        return stored.template
    }

    /** The keys of the parts that the list at [objectKey] names, whoever wrote it. */
    fun partsNamedIn(
        groupId: GroupId,
        objectKey: String,
    ): Set<String> = partsOf(groupId, listAt(objectKey).template)

    /** How many of the parts that [saved] names are not stored. */
    fun missingParts(
        groupId: GroupId,
        saved: SavedTemplate,
    ): Int {
        val named = partsOf(groupId, saved)
        if (named.isEmpty()) return 0
        val stored = objects.list(TemplateKeys.partsOf(groupId)).mapTo(HashSet()) { it.key }
        return named.count { it !in stored }
    }

    private fun partsOf(
        groupId: GroupId,
        saved: SavedTemplate,
    ): Set<String> = saved.parts.mapTo(HashSet()) { TemplateKeys.partsOf(groupId) + it.sha256 }

    /** Puts [version] together as the `.tar.gz` a person can open, while it is sent. */
    fun writeArchive(
        version: TemplateVersion,
        target: OutputStream,
    ) {
        val saved = read(version.objectKey, version.sha256)
        TemplateArchive(target).use { archive ->
            val content = Content(version.groupId, saved.parts.iterator())
            saved.files.forEach { archive.addNext(it.path, it.sizeBytes, content) }
            saved.emptyDirectories.forEach(archive::addDirectory)
        }
    }

    /** One part after the other, each fetched when its turn comes. */
    private inner class Content(
        private val groupId: GroupId,
        private val parts: Iterator<SavedPart>,
    ) : InputStream() {
        private var current = ByteArrayInputStream(ByteArray(0))

        override fun read(): Int = if (available() > 0) current.read() else -1

        override fun read(
            target: ByteArray,
            offset: Int,
            length: Int,
        ): Int = if (available() > 0) current.read(target, offset, length) else -1

        override fun available(): Int {
            while (current.available() == 0 && parts.hasNext()) current = part(groupId, parts.next()).inputStream()
            return current.available()
        }
    }

    private fun part(
        groupId: GroupId,
        part: SavedPart,
    ): ByteArray {
        val key = TemplateKeys.partsOf(groupId) + part.sha256
        val stored = download(key, TemplateObjects.MAX_STORED_PART_BYTES)
        val content = GZIPInputStream(stored.inputStream()).use { it.readNBytes(part.sizeBytes + 1) }
        if (content.size != part.sizeBytes || sha256Of(content) != part.sha256) {
            throw IOException("$key does not hold what its name says")
        }
        return content
    }

    private fun download(
        key: String,
        limit: Int,
    ): ByteArray = Bounded(key, limit).also { objects.download(key, it) }.toByteArray()

    private class Bounded(
        private val key: String,
        private val limit: Int,
    ) : ByteArrayOutputStream() {
        override fun write(
            content: ByteArray,
            offset: Int,
            length: Int,
        ) {
            if (size() + length > limit) throw IOException("$key has more than $limit bytes")
            super.write(content, offset, length)
        }
    }

    private companion object {
        fun sha256Of(content: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(content).toHexString()
    }
}
