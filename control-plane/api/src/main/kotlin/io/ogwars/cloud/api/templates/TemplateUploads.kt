package io.ogwars.cloud.api.templates

import io.ogwars.cloud.api.web.StoredUpload
import io.ogwars.cloud.api.web.Uploads
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.util.unit.DataSize
import java.io.IOException
import java.io.InputStream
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

/** Streams [body] into [key] unless its first bytes are not [type]'s; [declaredLength] is -1 when the client sent none. */
fun Uploads.store(
    key: String,
    type: UploadType,
    body: InputStream,
    declaredLength: Long,
    limits: TemplateProperties,
): StoredUpload =
    store(key, body, declaredLength, limits.maxUploadSize, type.headSize) { head ->
        require(type.accepts(head)) { type.refusal }
    }
