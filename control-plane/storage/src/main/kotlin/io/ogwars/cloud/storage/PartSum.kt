package io.ogwars.cloud.storage

import java.nio.ByteBuffer

/** The SHA-256 a part goes by (D-0323), small enough to keep a large world's million of them. */
data class PartSum(
    private val first: Long,
    private val second: Long,
    private val third: Long,
    private val fourth: Long,
) {
    /** The name it is stored under. */
    override fun toString(): String =
        ByteBuffer
            .allocate(BYTES)
            .putLong(first)
            .putLong(second)
            .putLong(third)
            .putLong(fourth)
            .array()
            .toHexString()

    companion object {
        private const val BYTES = 32
        private val NAME = Regex("[0-9a-f]{${2 * BYTES}}")

        fun of(sha256: ByteArray): PartSum {
            require(sha256.size == BYTES) { "A part's hash has ${sha256.size} bytes" }
            return ByteBuffer.wrap(sha256).run { PartSum(long, long, long, long) }
        }

        /** The sum in a stored part's [name]; null if it is none. */
        fun parse(name: String): PartSum? = if (NAME.matches(name)) of(name.hexToByteArray()) else null
    }
}
