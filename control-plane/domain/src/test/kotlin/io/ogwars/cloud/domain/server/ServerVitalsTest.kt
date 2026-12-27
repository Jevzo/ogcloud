package io.ogwars.cloud.domain.server

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class ServerVitalsTest {
    private val backend =
        ServerVitals(ticksPerSecond = 19.9, millisPerTick = 12.5, memoryUsedBytes = 512, memoryMaxBytes = 1_024)

    @Test
    fun `backends report their ticks, proxies only their memory`() {
        backend.isPlausible shouldBe true
        backend.copy(ticksPerSecond = null, millisPerTick = null).isPlausible shouldBe true
    }

    @Test
    fun `what no server can have is not plausible`() {
        listOf(
            backend.copy(ticksPerSecond = Double.NaN),
            backend.copy(millisPerTick = Double.POSITIVE_INFINITY),
            backend.copy(ticksPerSecond = -1.0),
            backend.copy(memoryUsedBytes = -1),
            backend.copy(memoryMaxBytes = 0),
        ).map { it.isPlausible } shouldBe List(5) { false }
    }
}
