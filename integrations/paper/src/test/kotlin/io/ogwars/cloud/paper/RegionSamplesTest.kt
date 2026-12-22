package io.ogwars.cloud.paper

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.UUID

class RegionSamplesTest {
    @Test
    fun `heartbeats report the slowest region holding players, and full speed without any`() {
        val samples = RegionSamples(Duration.ofSeconds(10)) { now }
        samples.tps() shouldBe 20.0
        samples.mspt() shouldBe 0.0

        val steve = UUID.randomUUID()
        val alex = UUID.randomUUID()
        samples.record(steve, 19.5, 30.0)
        samples.record(alex, 20.03, 4.0)
        samples.tps() shouldBe 19.5
        samples.mspt() shouldBe 30.0

        samples.keep(setOf(alex))
        samples.tps() shouldBe 20.0
        samples.mspt() shouldBe 4.0
    }

    @Test
    fun `a region that stops answering falls behind from then on`() {
        val samples = RegionSamples(Duration.ofSeconds(10)) { now }
        samples.record(UUID.randomUUID(), 20.0, 5.0)

        now += Duration.ofSeconds(10).toNanos()
        samples.tps() shouldBe 20.0
        samples.mspt() shouldBe 5.0

        now += Duration.ofSeconds(30).toNanos()
        samples.tps() shouldBe 5.0
        samples.mspt() shouldBe 30_000.0
    }

    private var now = 0L
}
