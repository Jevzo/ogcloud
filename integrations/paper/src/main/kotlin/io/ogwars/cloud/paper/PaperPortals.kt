package io.ogwars.cloud.paper

import io.ogwars.cloud.bukkit.BukkitPortalBlocks
import io.ogwars.cloud.portal.BlockKind
import io.ogwars.cloud.portal.BlockLook
import io.ogwars.cloud.portal.BlockPosition
import io.ogwars.cloud.portal.PortalHub
import io.ogwars.cloud.portal.PortalSurface
import io.ogwars.cloud.text.PortalKind
import io.papermc.paper.event.entity.EntityInsideBlockEvent
import io.papermc.paper.math.Position
import org.bukkit.Axis
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.data.BlockData
import org.bukkit.block.data.Orientable
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.plugin.Plugin

/** Paper's block changes, many in one packet; the world is read on the thread of its region, so Folia works too. */
internal class PaperPortalBlocks(
    private val plugin: Plugin,
) : BukkitPortalBlocks {
    private val shown: Map<PortalKind, BlockData> =
        mapOf(
            PortalKind.NETHER_X to upright(Axis.X),
            PortalKind.NETHER_Z to upright(Axis.Z),
            PortalKind.END to Material.END_PORTAL.createBlockData(),
        )

    override fun draw(
        connection: Player,
        surface: PortalSurface,
    ) = connection.sendMultiBlockChange(surface.blocks.associate { it.toPaper() to shown.getValue(surface.kind) })

    override fun restore(
        connection: Player,
        world: String,
        blocks: Set<BlockPosition>,
    ) {
        val there = plugin.server.getWorld(world) ?: return
        // A portal's chunks lie beside each other, so one region owns them all.
        val any = blocks.first()
        plugin.server.regionScheduler.execute(plugin, there, any.x shr CHUNK_BITS, any.z shr CHUNK_BITS) {
            if (connection.world != there) return@execute
            connection.sendMultiBlockChange(
                blocks.filter { there.has(it) }.associate { it.toPaper() to there.getBlockData(it.x, it.y, it.z) },
            )
        }
    }

    override fun look(world: World): BlockLook =
        { at ->
            // Whatever is not loaded is no place to paint in, and shall not be loaded for it.
            if (world.has(at)) kindOf(world, at) else BlockKind.Solid
        }

    private fun kindOf(
        world: World,
        at: BlockPosition,
    ): BlockKind {
        val block = world.getBlockAt(at.x, at.y, at.z)
        return when (block.type) {
            Material.NETHER_PORTAL -> {
                val axis = (block.blockData as Orientable).axis
                BlockKind.Portal(if (axis == Axis.X) PortalKind.NETHER_X else PortalKind.NETHER_Z)
            }

            Material.END_PORTAL -> {
                BlockKind.Portal(PortalKind.END)
            }

            else -> {
                if (block.isPassable) BlockKind.Open else BlockKind.Solid
            }
        }
    }

    private fun upright(axis: Axis) = (Material.NETHER_PORTAL.createBlockData() as Orientable).also { it.axis = axis }

    private fun World.has(at: BlockPosition) = isChunkLoaded(at.x shr CHUNK_BITS, at.z shr CHUNK_BITS)

    private fun BlockPosition.toPaper() = Position.block(x, y, z)

    private companion object {
        const val CHUNK_BITS = 4
    }
}

/** Portals that stood in the world before keep their blocks, but no longer what Minecraft does with whoever is in them. */
internal class PortalEffects(
    private val portals: PortalHub<*>,
) : Listener {
    @EventHandler(priority = EventPriority.LOWEST)
    fun onInside(event: EntityInsideBlockEvent) {
        val block = event.block
        if (block.type != Material.NETHER_PORTAL && block.type != Material.END_PORTAL) return
        if (portals.fills(block.world.name, BlockPosition(block.x, block.y, block.z))) event.isCancelled = true
    }
}
