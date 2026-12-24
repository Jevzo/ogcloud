package io.ogwars.cloud.api.web

import org.springframework.util.unit.DataSize
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream

/** A request's body is larger than its endpoint takes. */
class BodyTooLargeException(
    limit: DataSize,
) : IOException("The request may be at most ${limit.toMegabytes()} MB")

/** Counts what passes and stops at [limit], marking [exceeded], since what reads it may wrap the exception. */
class BoundedInputStream(
    source: InputStream,
    private val limit: DataSize,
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
        if (count > limit.toBytes()) {
            exceeded = true
            throw BodyTooLargeException(limit)
        }
    }
}
