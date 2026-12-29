package io.ogwars.cloud.domain.privacy

import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.util.HexFormat

class AddressFingerprintsTest {
    private val fingerprints = AddressFingerprints(ByteArray(32) { it.toByte() })

    private fun of(
        address: String,
        by: AddressFingerprints = fingerprints,
    ) = HexFormat.of().formatHex(by.of(InetAddress.ofLiteral(address)))

    @Test
    fun `an address has one fingerprint, which another key does not give`() {
        of("203.0.113.7") shouldBe of("203.0.113.7")
        of("203.0.113.7") shouldNotBe of("203.0.113.8")
        of("203.0.113.7") shouldNotBe of("203.0.113.7", AddressFingerprints(ByteArray(32) { 7 }))
        of("::ffff:203.0.113.7") shouldBe of("203.0.113.7")
    }

    @Test
    fun `devices in one home share the network of version 6`() {
        of("2001:db8:1:2:aaaa::1") shouldBe of("2001:db8:1:2:bbbb::2")
        of("2001:db8:1:2::1") shouldNotBe of("2001:db8:1:3::1")
    }
}
