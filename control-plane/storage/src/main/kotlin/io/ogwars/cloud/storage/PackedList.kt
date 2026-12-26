package io.ogwars.cloud.storage

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/**
 * A list as it is stored: one gzip file and nothing behind it. Java's own reader passes over what follows, so a list could
 * count here that no server's loader takes.
 */
internal class PackedList(
    private val stored: ByteArray,
) {
    private val inflater = Inflater(true)
    private val checksum = CRC32()
    private val packed: ByteArrayInputStream

    val content: InputStream

    init {
        if (stored.size < HEADER_BYTES + TRAILER_BYTES || HEADER.indices.any { stored[it] != HEADER[it] }) {
            throw IOException("Not a gzip file, or one with a name or a comment")
        }
        packed = ByteArrayInputStream(stored, HEADER_BYTES, stored.size - HEADER_BYTES)
        content = CheckedInputStream(InflaterInputStream(packed, inflater), checksum)
    }

    /** Checks the end, once [content] was read as far as anybody wants it. */
    fun finish() {
        if (content.read() != -1) throw IOException("The list goes on past its end")
        if (inflater.remaining + packed.available() != TRAILER_BYTES) throw IOException("Something follows the list")
        val trailer =
            ByteBuffer.wrap(stored, stored.size - TRAILER_BYTES, TRAILER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        if (trailer.int != checksum.value.toInt() || trailer.int != inflater.bytesWritten.toInt()) {
            throw IOException("The list is damaged")
        }
    }

    private companion object {
        /** Gzip's mark, deflate as its method, and no optional fields; a time, a level and a system follow. */
        val HEADER = byteArrayOf(0x1f, 0x8b.toByte(), 8, 0)
        const val HEADER_BYTES = 10
        const val TRAILER_BYTES = 8
    }
}
