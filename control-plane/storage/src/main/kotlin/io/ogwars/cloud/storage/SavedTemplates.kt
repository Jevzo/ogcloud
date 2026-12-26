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
import java.time.Instant
import java.util.zip.GZIPInputStream

internal fun sha256Of(content: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(content).toHexString()

/** Reads templates that game servers' agents saved in parts (D-0323). */
class SavedTemplates(
    private val objects: ObjectStore,
) {
    /** The list at [objectKey], whoever wrote it. */
    fun listAt(objectKey: String): SavedTemplate =
        SavedTemplate(download(objectKey, TemplateObjects.MAX_MANIFEST_BYTES))

    /** As [listAt]; throws [IllegalArgumentException] unless it has the hash [sha256]. */
    fun read(
        objectKey: String,
        sha256: String,
    ): SavedTemplate =
        listAt(objectKey).also { require(it.sha256 == sha256) { "$objectKey does not have the hash $sha256" } }

    /** How many of the parts [named] are not stored for the group. */
    fun missingParts(
        groupId: GroupId,
        named: Set<PartSum>,
    ): Int {
        if (named.isEmpty()) return 0
        var stored = 0
        eachPart(groupId) { sum, _ -> if (sum in named) stored++ }
        return named.size - stored
    }

    /** Calls [action] with every part stored for the group and the moment it was. */
    fun eachPart(
        groupId: GroupId,
        action: (PartSum, Instant) -> Unit,
    ) {
        val prefix = TemplateKeys.partsOf(groupId)
        objects.each(prefix) { part ->
            PartSum.parse(part.key.removePrefix(prefix))?.let { action(it, part.lastModified) }
        }
    }

    /**
     * Puts [version] together as the `.tar.gz` a person can open, while it is sent. Nothing is sent before the whole list is
     * checked and its first part is there. What fails later leaves [target] open, so that half an archive never ends like a
     * whole one.
     */
    fun writeArchive(
        version: TemplateVersion,
        target: OutputStream,
    ) {
        val saved = read(version.objectKey, version.sha256)
        saved.entries().forEach { _ -> }
        val content = Content(version.groupId, saved.entries().filterIsInstance<SavedPart>().iterator())
        content.available()
        val archive = TemplateArchive(target)
        saved.entries().forEach { entry ->
            when (entry) {
                is SavedFile -> {
                    archive.addNext(entry.path, entry.sizeBytes, content)
                }

                is SavedDirectory -> {
                    archive.addDirectory(entry.path)
                }

                is SavedPart, is SavedInBackground -> {}
            }
        }
        archive.close()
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
        val key = "${TemplateKeys.partsOf(groupId)}${part.sum}"
        val stored = download(key, TemplateObjects.MAX_STORED_PART_BYTES)
        val content = GZIPInputStream(stored.inputStream()).use { it.readNBytes(part.sizeBytes + 1) }
        if (content.size != part.sizeBytes || sha256Of(content) != part.sum.toString()) {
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
}
