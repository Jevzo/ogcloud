package io.ogwars.cloud.contracts

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.Duration

class TypedDurationsTest {
    @Test
    fun `minus one never ends`() {
        TypedDurations.parse("-1") shouldBe null
        TypedDurations.format(null) shouldBe "-1"
    }

    @ParameterizedTest
    @CsvSource(
        "30d, 2592000",
        "1h 30m, 5400",
        "1w, 604800",
        "1M, 2629800",
        "1Y, 31557600",
        "' 2d   5s ', 172805",
        "7d12h, 648000",
    )
    fun `parses every unit with v1 lengths`(
        text: String,
        seconds: Long,
    ) {
        TypedDurations.parse(text) shouldBe Duration.ofSeconds(seconds)
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "5", "5x", "-5d", "0d", "d", "7d12", "d7d"])
    fun `rejects malformed durations`(text: String) {
        shouldThrow<IllegalArgumentException> { TypedDurations.parse(text) }
    }

    @ParameterizedTest
    @ValueSource(strings = ["100Y 1s", "9999Y", "99999999999999999Y"])
    fun `longer than a lifetime is for ever`(text: String) {
        shouldThrow<IllegalArgumentException> { TypedDurations.parse(text) }.message shouldBe
            "At most 100 years; use -1 for what never ends"
    }

    @ParameterizedTest
    @ValueSource(strings = ["1Y 2M 3w 4d 5h 6m 7s", "30d", "1h 30m", "100Y"])
    fun `format reverses parse`(text: String) {
        TypedDurations.format(TypedDurations.parse(text)) shouldBe text.replace("30d", "4w 2d")
    }
}
