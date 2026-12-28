package io.ogwars.cloud.node.core.text

import io.ogwars.cloud.contracts.TypedDurations
import io.ogwars.cloud.text.toPlain
import io.kotest.matchers.shouldBe
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class TimeSpansTest {
    private val messages = Messages.load()

    @ParameterizedTest
    @CsvSource(
        "7d, 7 days",
        "1w 1s, 7 days 1 hour",
        "6d 23h, 6 days 23 hours",
        "1d 1h 1m, 1 day 2 hours",
        "23h 59m 59s, 1 day",
        "1h 30m, 1 hour 30 minutes",
        "59m 59s, 59 minutes 59 seconds",
        "61s, 1 minute 1 second",
        "1s, 1 second",
        "1M, 1 month",
        "30d 10h 29m, 1 month",
        "2M 3d, 2 months 3 days",
        "1Y, 1 year",
        "12M, 1 year",
        "1Y 6M, 1 year 6 months",
        "100Y, 100 years",
    )
    fun `a length is told in its two largest units, rounded up`(
        typed: String,
        told: String,
    ) {
        messages.timeSpan(checkNotNull(TypedDurations.parse(typed))).toPlain() shouldBe told
    }

    @ParameterizedTest
    @CsvSource("PT0S, 0 seconds", "PT0.2S, 1 second", "P6DT23H59M59.7S, 7 days")
    fun `a moment after it began it is still told in full`(
        left: java.time.Duration,
        told: String,
    ) {
        messages.timeSpan(left).toPlain() shouldBe told
    }
}
