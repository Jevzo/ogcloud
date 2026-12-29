package io.ogwars.cloud.domain.store

import java.io.InputStream
import java.io.OutputStream
import java.time.Instant

data class StoredObject(
    val key: String,
    val sizeBytes: Long,
    val lastModified: Instant,
)

/** Templates, runtime bundles and files on cases in S3-compatible storage (D-0010); the storage module implements it. */
interface ObjectStore {
    /** Streams [content] of unknown length into [key]; large inputs are uploaded in parts. */
    fun upload(
        key: String,
        content: InputStream,
    )

    /** Only the bytes in [range] when it is given, both ends included. */
    fun download(
        key: String,
        target: OutputStream,
        range: LongRange? = null,
    )

    fun head(key: String): StoredObject?

    /** Calls [action] with each object below [prefix]; for more of them than fit in memory. */
    fun each(
        prefix: String,
        action: (StoredObject) -> Unit,
    )

    fun list(prefix: String): List<StoredObject> = buildList { each(prefix, ::add) }

    /** What stands between [prefix] and the next slash in the keys below it, each name once. */
    fun foldersIn(prefix: String): Set<String>

    fun delete(key: String)

    fun deleteAll(keys: Collection<String>)

    /** Aborts multipart uploads started before [cutoff]; returns how many (D-0043). */
    fun abortStaleUploads(cutoff: Instant): Int
}
