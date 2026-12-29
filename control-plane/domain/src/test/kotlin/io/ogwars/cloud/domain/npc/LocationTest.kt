package io.ogwars.cloud.domain.npc

import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrow
import org.junit.jupiter.api.Test

class LocationTest {
    private val place = Location("world", 0.5, 64.0, 0.5)

    @Test
    fun `an NPC stands in a world with a name, at coordinates that are numbers`() {
        shouldNotThrowAny { place.copy(world = "w".repeat(255)).requireValid() }

        listOf(
            place.copy(world = " "),
            place.copy(world = "wor\nld"),
            place.copy(world = "w".repeat(256)),
            place.copy(x = Double.NaN),
            place.copy(yaw = Float.POSITIVE_INFINITY),
        ).forEach { shouldThrow<IllegalArgumentException> { it.requireValid() } }
    }
}
