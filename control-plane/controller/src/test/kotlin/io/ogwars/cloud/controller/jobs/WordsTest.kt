package io.ogwars.cloud.controller.jobs

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Duration

class WordsTest {
    @Test
    fun `job messages say durations and counts in words`() {
        Duration.ofMinutes(13).inWords() shouldBe "13 minutes"
        Duration.ofHours(2).inWords() shouldBe "2 hours"
        Duration.ofSeconds(90).inWords() shouldBe "1 minute 30 seconds"
        Duration.ofHours(1).inWords() shouldBe "1 hour"
        Duration.ZERO.inWords() shouldBe "0 seconds"
        counted(1, "server") shouldBe "1 server"
        counted(3, "server") shouldBe "3 servers"
    }
}
