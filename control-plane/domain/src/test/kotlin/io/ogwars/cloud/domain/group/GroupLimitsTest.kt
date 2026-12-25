package io.ogwars.cloud.domain.group

import io.kotest.assertions.throwables.shouldThrow
import org.junit.jupiter.api.Test
import java.time.Duration

class GroupLimitsTest {
    private val lobby = group()

    @Test
    fun `what PostgreSQL could not keep, or no network needs, is refused`() {
        val day = Duration.ofDays(1)
        GroupLimits.check(with(maxInstances = 1_000, up = 0.875, down = 0.125, cooldown = day).copy(drainTimeout = day))

        listOf(
            with(maxInstances = 1_001),
            with(up = 0.8002, down = 0.8001),
            with(cooldown = Duration.ofSeconds(4_000_000_000)),
            lobby.copy(drainTimeout = Duration.ofSeconds(4_294_967_297)),
        ).forEach { shouldThrow<IllegalArgumentException> { GroupLimits.check(it) } }
    }

    private fun with(
        maxInstances: Int = lobby.scaling.maxInstances,
        up: Double = lobby.scaling.scaleUpThreshold,
        down: Double = lobby.scaling.scaleDownThreshold,
        cooldown: Duration = lobby.scaling.cooldown,
    ) = lobby.copy(
        scaling =
            lobby.scaling.copy(
                maxInstances = maxInstances,
                scaleUpThreshold = up,
                scaleDownThreshold = down,
                cooldown = cooldown,
            ),
    )
}
