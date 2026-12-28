package io.ogwars.cloud.domain.portal

import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.network.RoutingStrategy
import io.ogwars.cloud.text.PortalKind
import io.ogwars.cloud.text.PortalName
import io.ogwars.cloud.text.PortalShape
import java.util.UUID

/** Where a portal is: [x], [y] and [z] are the lowest coordinates of what [shape] fills. */
data class PortalPlace(
    val kind: PortalKind,
    val world: String,
    val x: Int,
    val y: Int,
    val z: Int,
    val shape: PortalShape,
) {
    fun requireValid() {
        require(world.isNotBlank() && world.none(Char::isISOControl)) { "The portal names no world" }
        require(x in SIDEWAYS && z in SIDEWAYS && y in HEIGHT) { "The portal is outside of any world" }
        shape.requireValid()
    }

    private companion object {
        // What a block's position can say in the game's protocol, less the room for the largest shape.
        val SIDEWAYS = -30_000_000..30_000_000
        val HEIGHT = -2048..2047 - PortalShape.MAX_SIDE
    }
}

/** Moves whoever walks into it to [target]; no routing uses the network's default. */
data class PortalTarget(
    val groupId: GroupId,
    val routingStrategy: RoutingStrategy?,
)

/** A portal on every server of [groupId], drawn for the players there (D-0361). */
data class Portal(
    val id: UUID,
    val groupId: GroupId,
    val name: String,
    val place: PortalPlace,
    val target: PortalTarget,
) {
    /** Refuses what cannot be drawn or named, before the portal is saved. */
    fun requireValid() {
        require(PortalName.matches(name)) {
            "A portal's name has 1 to 32 letters, digits, '-' or '_', not '$name'"
        }
        place.requireValid()
    }
}
