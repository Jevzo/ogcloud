package io.ogwars.cloud.api.templates

import io.ogwars.cloud.api.web.ApiException
import io.ogwars.cloud.api.web.BoundedInputStream
import io.ogwars.cloud.domain.store.ObjectStore
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.util.unit.DataSize
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.GZIPInputStream

/** `ogcloud.templates.*` */
@ConfigurationProperties("ogcloud.templates")
data class TemplateProperties(
    /** Uploads above this are refused (D-0087, D-0103), modpacks included (D-0273). */
    val maxUploadSize: DataSize = DataSize.ofGigabytes(DEFAULT_MAX_GIGABYTES),
) {
    private companion object {
        const val DEFAULT_MAX_GIGABYTES = 20L
    }
}

class UploadTooLargeException(
    limit: DataSize,
) : ApiException(HttpStatus.CONTENT_TOO_LARGE, "Uploads may be at most ${limit.toMegabytes()} MB")

private val ZIP = listOf('P'.code.toByte(), 'K'.code.toByte(), 0x03, 0x04)

/** What an upload's first [headSize] bytes must be, and what the caller is told when they are not. */
enum class UploadType(
    val headSize: Int,
    val refusal: String,
    val accepts: (ByteArray) -> Boolean,
) {
    TEMPLATE(TAR_GZ_HEAD, "Templates are .tar.gz archives", ::startsTarGz),
    MODRINTH_PACK(ZIP.size, "Modrinth packs are .mrpack files, which are zips", { it.toList() == ZIP }),
    SERVER_PACK(ZIP.size, "Server packs are .zip files", { it.toList() == ZIP }),
}

/** Enough compressed bytes to read an archive's first block, whatever gzip put before it. */
private const val TAR_GZ_HEAD = 8_192
private const val TAR_BLOCK = 512
private const val TAR_MARK_AT = 257
private const val TAR_MARK = "ustar"

/**
 * Whether [head] starts a gzipped tar: any other file would make a STATIC group wipe its volume and then never start.
 * An empty tar is a block of zeros.
 */
private fun startsTarGz(head: ByteArray): Boolean {
    val block =
        try {
            GZIPInputStream(head.inputStream()).readNBytes(TAR_BLOCK)
        } catch (_: IOException) {
            return false
        }
    if (block.size < TAR_BLOCK) return false
    return String(block, TAR_MARK_AT, TAR_MARK.length, Charsets.US_ASCII) == TAR_MARK || block.all { it == 0.toByte() }
}

/** The bytes an upload stored. */
data class StoredUpload(
    val sha256: String,
    val sizeBytes: Long,
)

/** Request bodies streamed into object storage while they are checked, counted and hashed (D-0087). */
@Component
class Uploads(
    private val objects: ObjectStore,
    private val properties: TemplateProperties,
) {
    /** [declaredLength] is -1 when the client sent none. Nothing stays under [key] when the upload is refused. */
    fun store(
        key: String,
        type: UploadType,
        body: InputStream,
        declaredLength: Long,
    ): StoredUpload {
        val limit = properties.maxUploadSize
        if (declaredLength > limit.toBytes()) throw UploadTooLargeException(limit)
        val digest = MessageDigest.getInstance(SHA_256)
        val counted = BoundedInputStream(DigestInputStream(checked(type, body), digest), limit)
        try {
            objects.upload(key, counted)
        } catch (e: Exception) {
            // The storage wraps what the stream threw; the flag tells an oversized upload from a failure.
            if (counted.exceeded) throw UploadTooLargeException(limit)
            throw e
        }
        return StoredUpload(HexFormat.of().formatHex(digest.digest()), counted.count)
    }

    /** Refuses another file type before a byte is stored. */
    private fun checked(
        type: UploadType,
        body: InputStream,
    ): InputStream {
        val stream = PushbackInputStream(body, type.headSize)
        val head = stream.readNBytes(type.headSize)
        require(type.accepts(head)) { type.refusal }
        stream.unread(head)
        return stream
    }

    private companion object {
        const val SHA_256 = "SHA-256"
    }
}
