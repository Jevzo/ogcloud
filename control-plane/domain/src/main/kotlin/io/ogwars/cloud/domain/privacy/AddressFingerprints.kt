package io.ogwars.cloud.domain.privacy

import java.net.Inet4Address
import java.net.InetAddress

/** What is kept of an address players join from: enough to see that two come from the same one, never which (D-0365). */
class AddressFingerprints(
    key: ByteArray,
) {
    private val hash = KeyedHash(key)

    /** A home has one address of version 4, and of version 6 one network, in which its devices change theirs daily. */
    fun of(address: InetAddress): ByteArray =
        hash.of(if (address is Inet4Address) address.address else address.address.copyOf(HOME_NETWORK_BYTES))

    private companion object {
        const val HOME_NETWORK_BYTES = 8
    }
}
