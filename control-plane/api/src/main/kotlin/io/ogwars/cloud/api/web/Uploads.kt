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
import java.util.concurrent.Semaphore

class UploadTooLargeException(
    limit: DataSize,
) : ApiException(HttpStatus.CONTENT_TOO_LARGE, "Uploads may be at most ${limit.toMegabytes()} MB")

class TooManyUploadsException :
    ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Too many files are being uploaded; try again in a moment")

/** The bytes an upload stored. */
data class StoredUpload(
    val sha256: String,
    val sizeBytes: Long,
)

/** Who shares the places for uploads; the files of cases never take them all, or no template would come in. */
enum class UploadShare(
    val places: Int,
) {
    TEMPLATES(Uploads.MAX_AT_ONCE),
    CASE_FILES(4),
}

/** Request bodies streamed into object storage while they are checked, counted and hashed (D-0087). */
@Component
class Uploads(
    private val objects: ObjectStore,
) {
    private val places = Semaphore(MAX_AT_ONCE)
    private val shares = UploadShare.entries.associateWith { Semaphore(it.places) }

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
        share: UploadShare = UploadShare.TEMPLATES,
        check: (ByteArray) -> Unit,
    ): StoredUpload {
        if (declaredLength > limit.toBytes()) throw UploadTooLargeException(limit)
        return shares.getValue(share).held { places.held { stream(key, body, limit, headSize, check) } }
    }

    private fun <T> Semaphore.held(block: () -> T): T {
        if (!tryAcquire()) throw TooManyUploadsException()
        try {
            return block()
        } finally {
            release()
        }
    }

    private fun stream(
        key: String,
        body: InputStream,
        limit: DataSize,
        headSize: Int,
        check: (ByteArray) -> Unit,
    ): StoredUpload {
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

    companion object {
        /** Each holds a part in memory twice, 32 MiB, and a full heap would end sign-ins and everything else too. */
        const val MAX_AT_ONCE = 10

        private const val SHA_256 = "SHA-256"
    }
}
