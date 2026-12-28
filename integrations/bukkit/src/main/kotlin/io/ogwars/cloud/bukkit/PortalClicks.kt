package io.ogwars.cloud.bukkit

import io.ogwars.cloud.node.core.command.prefixed
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.portal.BlockLook
import io.ogwars.cloud.portal.PortalBlocks
import io.ogwars.cloud.portal.PortalHub
import io.ogwars.cloud.portal.PortalWands
import io.ogwars.cloud.portal.reply
import io.ogwars.cloud.text.toLegacy
import org.bukkit.Material
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.inventory.ItemStack
import java.util.UUID

/** How a line shows portal blocks and reads the world's own. */
interface BukkitPortalBlocks : PortalBlocks<Player> {
    /** What stands in the blocks of [world], for the thread that owns the player who clicks there. */
    fun look(world: World): BlockLook
}

/** The blaze rod with which admins paint portals (D-0361): any one draws, but only while its holder paints. */
class PortalWand(
    private val server: Server,
    private val line: BukkitLine,
    private val messages: Messages,
) {
    fun give(player: UUID) {
        val online = server.getPlayer(player) ?: return
        line.player(online) {
            if (online.inventory.contains(WAND)) return@player
            online.inventory.addItem(wand())
            if (!online.inventory.contains(WAND)) line.send(online, messages.prefixed(Message.PORTAL_WAND_NO_ROOM))
        }
    }

    fun isIn(event: PlayerInteractEvent) = event.item?.type == WAND

    /** Whether the main hand holds it, which the 1.8 API knows as the only one. */
    @Suppress("DEPRECATION")
    fun isHeldBy(player: Player) = player.itemInHand?.type == WAND

    private fun wand() =
        ItemStack(WAND).apply {
            // The 1.8 API the shared code targets takes only a string.
            itemMeta = itemMeta?.apply { displayName = messages.text(Message.PORTAL_WAND).toLegacy() }
        }

    private companion object {
        val WAND = Material.BLAZE_ROD
    }
}

/** Clicks with the wand paint; any other near a portal has the server wipe drawn blocks, so those go out again. */
class PortalClicks(
    private val hub: PortalHub<Player>,
    private val wands: PortalWands<Player>,
    private val wand: PortalWand,
    private val blocks: BukkitPortalBlocks,
    private val line: BukkitLine,
    private val messages: Messages,
) : Listener {
    // A click in the air comes cancelled, since it does nothing by itself.
    @EventHandler(priority = EventPriority.LOWEST)
    fun onClick(event: PlayerInteractEvent) {
        val player = event.player
        if (event.action != Action.PHYSICAL && wands.draws(player.uniqueId)) {
            // A right click comes once for each hand, and what the other one holds shall not act while the rod paints.
            if (wand.isIn(event)) {
                paint(event)
            } else if (wand.isHeldBy(player)) {
                event.isCancelled = true
            }
        }
        hub.clicked(player.uniqueId)
    }

    private fun paint(event: PlayerInteractEvent) {
        val player = event.player
        event.isCancelled = true
        val rightClick = event.action == Action.RIGHT_CLICK_AIR || event.action == Action.RIGHT_CLICK_BLOCK
        val eye = player.eyeLocation.toPosition()
        wands
            .clicked(player.uniqueId, player, eye, rightClick, blocks.look(player.world))
            ?.reply(messages)
            ?.let { line.send(player, it) }
    }
}
