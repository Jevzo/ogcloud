package io.ogwars.cloud.domain.network

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.argumentSet
import org.junit.jupiter.params.provider.MethodSource
import java.util.Base64

/** The server icon is a complete 64 × 64 PNG or none (D-0291). */
class ServerIconTest {
    @Test
    fun `a 64 x 64 PNG is taken, even one that does not compress`() {
        networkSettings(serverIcon = null).requireValid()
        networkSettings(serverIcon = serverIcon()).requireValid()
    }

    @ParameterizedTest
    @MethodSource("refusals")
    fun `anything else is refused with what is wrong`(
        icon: String,
        reason: String,
    ) {
        // Reading a stored icon never checks it.
        val settings = networkSettings(serverIcon = icon)

        shouldThrow<IllegalArgumentException> { settings.requireValid() }.message shouldBe "serverIcon: $reason"
    }

    @Test
    fun `a PNG cut off anywhere is refused`() {
        val png = decode(serverIcon())

        for (length in png.indices) {
            withClue("$length bytes") {
                shouldThrow<IllegalArgumentException> { requireServerIcon(encode(png.copyOf(length))) }.message shouldBe
                    "serverIcon: $DAMAGED"
            }
        }
    }

    private companion object {
        const val DAMAGED = "not a PNG, or a damaged one"

        @JvmStatic
        fun refusals(): List<Arguments> {
            val png = decode(serverIcon())
            val flipped = png.copyOf().also { it[png.size / 2] = (it[png.size / 2] + 1).toByte() }
            return listOf(
                argumentSet("too narrow", serverIcon(width = 32), "must be 64 × 64 pixels, not 32 × 64"),
                argumentSet("too high", serverIcon(height = 65), "must be 64 × 64 pixels, not 64 × 65"),
                argumentSet("another format", serverIcon(format = "gif"), DAMAGED),
                argumentSet("a damaged pixel", encode(flipped), DAMAGED),
                argumentSet("something behind it", encode(png + 0), DAMAGED),
                argumentSet("no text", "", DAMAGED),
                argumentSet("a data URL", "data:image/png;base64,${serverIcon()}", "not a PNG in base64"),
                argumentSet("too large", serverIcon(width = 128), "larger than 17 KiB"),
            )
        }

        fun decode(base64: String): ByteArray = Base64.getDecoder().decode(base64)

        fun encode(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
    }
}
