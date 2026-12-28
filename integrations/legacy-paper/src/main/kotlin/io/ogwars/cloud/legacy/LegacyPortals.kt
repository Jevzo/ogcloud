@file:Suppress("DEPRECATION") // 1.8 has no other way to a block's data than its numbers.

package io.ogwars.cloud.legacy

import io.ogwars.cloud.bukkit.BukkitLine
import io.ogwars.cloud.bukkit.BukkitPortalBlocks
import io.ogwars.cloud.bukkit.toPosition
import io.ogwars.cloud.bukkit.userOf
import io.ogwars.cloud.portal.BlockKind
import io.ogwars.cloud.portal.BlockLook
import io.ogwars.cloud.portal.BlockPosition
import io.ogwars.cloud.portal.PortalHub
import io.ogwars.cloud.portal.PortalSurface
import io.ogwars.cloud.text.PortalKind
import com.github.retrooper.packetevents.protocol.player.User
import com.github.retrooper.packetevents.util.Vector3i
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMultiBlockChange
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMultiBlockChange.EncodedBlock
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.entity.Player
import org.bukkit.event.Cancellable
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityPortalEvent
import org.bukkit.event.player.PlayerPortalEvent

/** 1.8's block changes, one packet for each chunk, with blocks as numbers. */
internal class LegacyPortalBlocks(
    private val line: BukkitLine,
    private val userOf: (Player) -> User? = ::userOf,
) : BukkitPortalBlocks {
    override fun draw(
        connection: Player,
        surface: PortalSurface,
    ) = send(connection, surface.blocks) { NUMBERS.getValue(surface.kind) }

    override fun restore(
        connection: Player,
        world: String,
        blocks: Set<BlockPosition>,
    ) = line.global {
        val there = connection.world
        if (there.name == world) {
            send(connection, blocks.filter { there.has(it) }) { number(there.getBlockAt(it.x, it.y, it.z)) }
        }
    }

    override fun look(world: World): BlockLook =
        { at ->
            // Whatever is not loaded is no place to paint in, and shall not be loaded for it.
            if (world.has(at)) kindOf(world.getBlockAt(at.x, at.y, at.z)) else BlockKind.Solid
        }

    private fun kindOf(block: Block): BlockKind {
        val portal = NUMBERS.entries.firstOrNull { it.value == number(block) }?.key
        return when {
            portal != null -> BlockKind.Portal(portal)
            block.type == Material.ENDER_PORTAL -> BlockKind.Portal(PortalKind.END)
            block.type.isSolid -> BlockKind.Solid
            else -> BlockKind.Open
        }
    }

    private fun send(
        player: Player,
        blocks: Collection<BlockPosition>,
        number: (BlockPosition) -> Int,
    ) {
        val user = userOf(player) ?: return
        blocks.groupBy { Vector3i(it.x shr CHUNK_BITS, 0, it.z shr CHUNK_BITS) }.forEach { (chunk, there) ->
            val changes = there.map { EncodedBlock(number(it), it.x, it.y, it.z) }
            user.sendPacket(WrapperPlayServerMultiBlockChange(chunk, null, changes.toTypedArray()))
        }
    }

    private fun World.has(at: BlockPosition) = isChunkLoaded(at.x shr CHUNK_BITS, at.z shr CHUNK_BITS)

    private companion object {
        const val CHUNK_BITS = 4
        const val DATA_BITS = 4

        /** A nether portal's data is its axis: 1 along x, 2 along z. */
        val NUMBERS =
            mapOf(
                PortalKind.NETHER_X to numberOf(Material.PORTAL, 1),
                PortalKind.NETHER_Z to numberOf(Material.PORTAL, 2),
                PortalKind.END to numberOf(Material.ENDER_PORTAL, 0),
            )

        fun number(block: Block) = numberOf(block.type, block.data.toInt())

        fun numberOf(
            type: Material,
            data: Int,
        ) = type.id shl DATA_BITS or data
    }
}

/** Portals that stood in the world before keep their blocks, but no longer what Minecraft does with whoever is in them. */
internal class LegacyPortalEffects(
    private val portals: PortalHub<*>,
) : Listener {
    @EventHandler(priority = EventPriority.LOWEST)
    fun onPlayer(event: PlayerPortalEvent) = keep(event, event.from)

    @EventHandler(priority = EventPriority.LOWEST)
    fun onEntity(event: EntityPortalEvent) = keep(event, event.from)

    private fun keep(
        event: Cancellable,
        from: Location,
    ) {
        if (portals.touchedAt(from.toPosition())) event.isCancelled = true
    }
}
