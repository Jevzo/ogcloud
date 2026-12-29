package io.ogwars.cloud.domain.store

import java.io.InputStream
import java.io.OutputStream
import java.time.Instant

/** Objects are stamped with [now] when uploaded, so tests can age them. */
class InMemoryObjectStore(
    var now: Instant = Instant.EPOCH,
) : ObjectStore {
    val objects = mutableMapOf<String, ByteArray>()
    private val modified = mutableMapOf<String, Instant>()
    var heads = 0

    override fun upload(
        key: String,
        content: InputStream,
    ) {
        objects[key] = content.readAllBytes()
        modified[key] = now
    }

    override fun download(
        key: String,
        target: OutputStream,
        range: LongRange?,
    ) {
        val content = objects.getValue(key)
        target.write(if (range == null) content else content.sliceArray(range.first.toInt()..range.last.toInt()))
    }

    override fun head(key: String) =
        objects[key]?.let { StoredObject(key, it.size.toLong(), modified.getValue(key)) }.also { heads++ }

    override fun each(
        prefix: String,
        action: (StoredObject) -> Unit,
    ) = objects
        .filterKeys { it.startsWith(prefix) }
        .forEach { (key, bytes) -> action(StoredObject(key, bytes.size.toLong(), modified.getValue(key))) }

    override fun foldersIn(prefix: String) =
        objects.keys
            .filter { it.startsWith(prefix) }
            .map { it.removePrefix(prefix) }
            .filter { '/' in it }
            .mapTo(mutableSetOf()) { it.substringBefore('/') }

    override fun delete(key: String) {
        objects.remove(key)
    }

    override fun deleteAll(keys: Collection<String>) = keys.forEach(::delete)

    var abortedBefore: Instant? = null

    override fun abortStaleUploads(cutoff: Instant): Int {
        abortedBefore = cutoff
        return 0
    }
}
