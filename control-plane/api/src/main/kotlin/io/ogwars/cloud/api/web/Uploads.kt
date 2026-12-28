package io.ogwars.cloud.api.web

import io.ogwars.cloud.domain.store.ObjectStore
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.util.unit.DataSize
import java.io.InputStream
import java.io.PushbackInputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat

class UploadTooLargeException(
    limit: DataSize,
) : ApiException(HttpStatus.CONTENT_TOO_LARGE, "Uploads may be at most ${limit.toMegabytes()} MB")

/** The bytes an upload stored. */
data class StoredUpload(
    val sha256: String,
    val sizeBytes: Long,
)

/** Request bodies streamed into object storage while they are checked, counted and hashed (D-0087). */
@Component
class Uploads(
    private val objects: ObjectStore,
) {
    /**
     * [declaredLength] is -1 when the client sent none; [check] gets the first [headSize] bytes and throws to refuse the
     * file before one is stored. Nothing stays under [key] when the upload is refused.
     */
    fun store(
        key: String,
        body: InputStream,
        declaredLength: Long,
        limit: DataSize,
        headSize: Int,
        check: (ByteArray) -> Unit,
    ): StoredUpload {
        if (declaredLength > limit.toBytes()) throw UploadTooLargeException(limit)
        val stream = PushbackInputStream(body, headSize)
        val head = stream.readNBytes(headSize)
        check(head)
        stream.unread(head)
        val digest = MessageDigest.getInstance(SHA_256)
        val counted = BoundedInputStream(DigestInputStream(stream, digest), limit)
        try {
            objects.upload(key, counted)
        } catch (e: Exception) {
            // The storage wraps what the stream threw; the flag tells an oversized upload from a failure.
            if (counted.exceeded) throw UploadTooLargeException(limit)
            throw e
        }
        return StoredUpload(HexFormat.of().formatHex(digest.digest()), counted.count)
    }

    private companion object {
        const val SHA_256 = "SHA-256"
    }
}
