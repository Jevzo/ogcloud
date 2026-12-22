package io.ogwars.cloud.controller.runtime

import java.io.InputStream
import java.security.MessageDigest
import java.util.HexFormat

/** Hashes of streams as lowercase hex. */
object Digests {
    const val SHA_1 = "SHA-1"
    const val SHA_256 = "SHA-256"
    const val SHA_512 = "SHA-512"

    fun of(
        input: InputStream,
        algorithm: String,
    ): String = of(input, setOf(algorithm)).getValue(algorithm)

    /** Several hashes of [input], read once and closed, by algorithm. */
    fun of(
        input: InputStream,
        algorithms: Set<String>,
    ): Map<String, String> {
        val digests = algorithms.associateWith(MessageDigest::getInstance)
        input.use {
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = it.read(buffer)
                if (read < 0) break
                digests.values.forEach { digest -> digest.update(buffer, 0, read) }
            }
        }
        return digests.mapValues { (_, digest) -> HexFormat.of().formatHex(digest.digest()) }
    }
}
