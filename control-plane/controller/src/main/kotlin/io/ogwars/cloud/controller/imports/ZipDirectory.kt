package io.ogwars.cloud.controller.imports

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.Path

/**
 * What a zip says about its directory before anybody opens it: Java reads the whole directory into memory, however long
 * it is. A file may hold several end records, and which one Java takes is its own business, so the largest counts.
 */
internal object ZipDirectory {
    private const val END = 0x06054b50
    private const val END_LENGTH = 22
    private const val END_DIRECTORY_SIZE = 12
    private const val LOCATOR = 0x07064b50
    private const val LOCATOR_LENGTH = 20
    private const val LOCATOR_POSITION = 8
    private const val ZIP64_END = 0x06064b50
    private const val ZIP64_END_LENGTH = 56
    private const val ZIP64_DIRECTORY_SIZE = 40

    /** The end record is followed by a comment of at most this length. */
    private const val MAX_COMMENT = 65_535

    fun announcedBytes(zip: Path): Long =
        FileChannel.open(zip).use { file ->
            val length = minOf(file.size(), (LOCATOR_LENGTH + END_LENGTH + MAX_COMMENT).toLong()).toInt()
            val tail = file.bytes(file.size() - length, length)
            (0..length - END_LENGTH)
                .filter { tail.getInt(it) == END }
                .maxOfOrNull { end -> maxOf(tail.unsigned(end + END_DIRECTORY_SIZE), file.zip64Bytes(tail, end)) }
                ?: 0
        }

    /** Zips past 4 GB or 65,535 entries name their directory's size in a second record, which a locator points to. */
    private fun FileChannel.zip64Bytes(
        tail: ByteBuffer,
        end: Int,
    ): Long {
        val locator = end - LOCATOR_LENGTH
        if (locator < 0 || tail.getInt(locator) != LOCATOR) return 0
        val position = tail.getLong(locator + LOCATOR_POSITION)
        if (position < 0 || position > size() - ZIP64_END_LENGTH) return 0
        val record = bytes(position, ZIP64_END_LENGTH)
        if (record.getInt(0) != ZIP64_END) return 0
        // Unsigned, so what looks negative is even larger.
        return record.getLong(ZIP64_DIRECTORY_SIZE).let { if (it < 0) Long.MAX_VALUE else it }
    }

    private fun ByteBuffer.unsigned(at: Int): Long = getInt(at).toUInt().toLong()

    private fun FileChannel.bytes(
        from: Long,
        length: Int,
    ): ByteBuffer {
        val buffer = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN)
        while (buffer.hasRemaining() && read(buffer, from + buffer.position()) >= 0) {
            // A read may bring less than was asked for.
        }
        return buffer
    }
}
