package io.ogwars.cloud.livestate

import io.ogwars.cloud.contracts.node.v1.PortalPatch
import io.ogwars.cloud.contracts.node.v1.PortalPlace.getDefaultInstance
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.network.RoutingStrategy
import io.ogwars.cloud.domain.portal.Portal
import io.ogwars.cloud.domain.portal.PortalPlace
import io.ogwars.cloud.domain.portal.PortalTarget
import io.ogwars.cloud.text.PortalKind
import io.ogwars.cloud.text.PortalShape
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.util.UUID

class PortalMessagesTest {
    private val portals =
        PortalKind.entries.map { kind ->
            val place = PortalPlace(kind, "world_nether", -5, 70, 12, PortalShape(listOf(".#.", "###")))
            val target =
                PortalTarget(GroupId("bedwars"), RoutingStrategy.LEAST_FILLED.takeIf { kind == PortalKind.END })
            Portal(UUID.randomUUID(), GroupId("lobby"), "gate", place, target)
        }

    @Test
    fun `portals of every kind survive the round trip`() {
        portals.map { it.toProto().toDomain() } shouldBe portals
    }

    @Test
    fun `a patch changes what it names and keeps the rest`() {
        val (stored, other, flat) = portals

        PortalPatch
            .newBuilder()
            .setName("well")
            .build()
            .applyTo(stored) shouldBe stored.copy(name = "well")
        PortalPatch
            .newBuilder()
            .setPlace(other.toProto().place)
            .setTarget(flat.toProto().target)
            .build()
            .applyTo(stored) shouldBe stored.copy(place = other.place, target = flat.target)
    }

    @Test
    fun `a portal of no kind is refused`() {
        val patch = PortalPatch.newBuilder().setPlace(getDefaultInstance()).build()

        shouldThrow<IllegalArgumentException> { patch.applyTo(portals.first()) }
    }
}
