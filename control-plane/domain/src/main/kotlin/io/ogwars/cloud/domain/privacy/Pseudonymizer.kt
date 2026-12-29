package io.ogwars.cloud.domain.privacy

import java.util.HexFormat

/**
 * Replaces personal identifiers in records that must outlive an erasure, such as audit entries
 * (D-0049). The same input and key always give the same pseudonym, so an erased person's
 * entries still group together without revealing who they were.
 */
class Pseudonymizer(
    key: ByteArray,
) {
    private val hash = KeyedHash(key)

    fun pseudonym(identifier: String): String =
        PREFIX + HexFormat.of().formatHex(hash.of(identifier.toByteArray(Charsets.UTF_8)), 0, PSEUDONYM_BYTES)

    private companion object {
        const val PSEUDONYM_BYTES = 12
        const val PREFIX = "erased-"
    }
}
