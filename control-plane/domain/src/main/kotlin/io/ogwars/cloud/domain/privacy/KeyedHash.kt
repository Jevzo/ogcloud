package io.ogwars.cloud.domain.privacy

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** HMAC-SHA256: the same input gives the same hash, which without the key says nothing about what went in. */
class KeyedHash(
    key: ByteArray,
) {
    private val keySpec: SecretKeySpec

    init {
        require(key.size >= MIN_KEY_BYTES) { "The key must have at least $MIN_KEY_BYTES bytes" }
        keySpec = SecretKeySpec(key.copyOf(), ALGORITHM)
    }

    fun of(input: ByteArray): ByteArray = Mac.getInstance(ALGORITHM).apply { init(keySpec) }.doFinal(input)

    private companion object {
        const val ALGORITHM = "HmacSHA256"
        const val MIN_KEY_BYTES = 32
    }
}
