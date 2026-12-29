package io.ogwars.cloud.portal

import io.ogwars.cloud.node.core.world.Position
import io.ogwars.cloud.text.PortalKind
import java.util.UUID

/** A player who may see portals: where they stand and the [connection] the platform's [PortalBlocks] send to. */
data class PortalViewer<C>(
    val uuid: UUID,
    val location: Position,
    val onGround: Boolean,
    val connection: C,
)

/** Shows blocks to one player that the world does not have (D-0361), from any thread. */
interface PortalBlocks<C> {
    fun draw(
        connection: C,
        surface: PortalSurface,
    )

    /** Shows what [world] really has there again, unless the player left it meanwhile. */
    fun restore(
        connection: C,
        world: String,
        blocks: Set<BlockPosition>,
    )
}
