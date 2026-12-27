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
            backend.copy(ticksPerSecond = 1e300),
            backend.copy(millisPerTick = 1e300),
            backend.copy(memoryUsedBytes = -1),
            backend.copy(memoryUsedBytes = 2_048),
            backend.copy(memoryUsedBytes = 0, memoryMaxBytes = 0),
            backend.copy(memoryMaxBytes = Long.MAX_VALUE),
        ).filter { it.isPlausible } shouldBe emptyList()
    }

    @Test
    fun `a server that ends or falls silent has no current vitals`() {
        val running = server(vitals = backend, lastHeartbeatAt = T0)
        val soon = T0.plusSeconds(10)

        running.currentVitals(soon) shouldBe backend
        running.copy(state = ServerState.DRAINING).currentVitals(soon) shouldBe backend
        running.copy(state = ServerState.STOPPING).currentVitals(soon) shouldBe null
        running.currentVitals(T0.plus(ServerVitals.VALID_FOR)) shouldBe null
    }
}
