package io.ogwars.cloud.domain.portal

import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.text.PortalKind
import io.ogwars.cloud.text.PortalShape
import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrow
import org.junit.jupiter.api.Test
import java.util.UUID

class PortalTest {
    private val place = PortalPlace(PortalKind.NETHER_X, "world", 0, 64, 0, PortalShape(listOf("##", "##")))
    private val portal =
        Portal(UUID.randomUUID(), GroupId("lobby"), "bedwars-gate", place, PortalTarget(GroupId("bedwars"), null))

    @Test
    fun `a portal is saved wherever the game has blocks`() {
        shouldNotThrowAny {
            portal.requireValid()
            portal.copy(place = place.copy(x = -30_000_000, y = -2048, z = 30_000_000)).requireValid()
            portal.copy(place = place.copy(y = 2_046)).requireValid()
            portal.copy(place = place.copy(kind = PortalKind.END, y = 2_047)).requireValid()
        }
    }

    @Test
    fun `what no server could draw or no admin could type is refused`() {
        listOf(
            portal.copy(name = ""),
            portal.copy(name = "the gate"),
            portal.copy(name = "g".repeat(33)),
            portal.copy(place = place.copy(world = " ")),
            portal.copy(place = place.copy(world = "wor\nld")),
            portal.copy(place = place.copy(x = 30_000_001)),
            portal.copy(place = place.copy(world = "w".repeat(256))),
            portal.copy(place = place.copy(y = -2_049)),
            portal.copy(place = place.copy(y = 2_047)),
            portal.copy(place = place.copy(kind = PortalKind.END, y = 2_048)),
            portal.copy(place = place.copy(shape = PortalShape(listOf("..")))),
        ).forEach { shouldThrow<IllegalArgumentException> { it.requireValid() } }
    }
}
