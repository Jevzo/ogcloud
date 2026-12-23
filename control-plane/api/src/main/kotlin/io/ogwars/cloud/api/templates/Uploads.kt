package io.ogwars.cloud.api.templates

import io.ogwars.cloud.domain.store.ObjectStore
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.stereotype.Component
import org.springframework.util.unit.DataSize
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat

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
) : RuntimeException("Uploads may be at most ${limit.toMegabytes()} MB")

private val ZIP = listOf('P'.code.toByte(), 'K'.code.toByte(), 0x03, 0x04)

/** What an upload must start with, and what the caller is told when it does not. */
enum class UploadType(
    val magic: List<Byte>,
    val refusal: String,
) {
    TEMPLATE(listOf(0x1f, 0x8b.toByte()), "Templates are .tar.gz archives"),
    MODRINTH_PACK(ZIP, "Modrinth packs are .mrpack files, which are zips"),
    SERVER_PACK(ZIP, "Server packs are .zip files"),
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
        val counted = BoundedInputStream(DigestInputStream(checked(type, body), digest), limit.toBytes())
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
        val stream = PushbackInputStream(body, type.magic.size)
        val head = stream.readNBytes(type.magic.size)
        require(head.toList() == type.magic) { type.refusal }
        stream.unread(head)
        return stream
    }

    private companion object {
        const val SHA_256 = "SHA-256"
    }
}

/** Counts what passes and stops at [limit], marking [exceeded], so an oversized upload never completes. */
private class BoundedInputStream(
    source: InputStream,
    private val limit: Long,
) : FilterInputStream(source) {
    var count = 0L
        private set
    var exceeded = false
        private set

    override fun read(): Int {
        val value = super.read()
        if (value >= 0) record(1)
        return value
    }

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val read = super.read(buffer, offset, length)
        if (read > 0) record(read.toLong())
        return read
    }

    private fun record(bytes: Long) {
        count += bytes
        if (count > limit) {
            exceeded = true
            throw IOException("Upload exceeds $limit bytes")
        }
    }
}
