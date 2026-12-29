package io.ogwars.cloud.bukkit

import io.ogwars.cloud.node.core.runtime.ServerRuntime
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.SignChangeEvent
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryType
import org.bukkit.event.player.AsyncPlayerChatEvent
import org.bukkit.event.player.PlayerCommandPreprocessEvent
import org.bukkit.event.player.PlayerEditBookEvent
import org.bukkit.inventory.ItemStack

/**
 * What muted players may not do: chat, commands for talking, signs, books and names from an anvil (D-0364). Each of
 * these comes first, so no other plugin passes the text on.
 */
class MuteListener(
    private val runtime: ServerRuntime,
    private val line: BukkitLine,
) : Listener {
    /** Paper asks this event before its own newer one, which then comes cancelled, so older plugins hear nothing either. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onChat(event: AsyncPlayerChatEvent) {
        if (refused(event.player)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onCommand(event: PlayerCommandPreprocessEvent) {
        val refusal = runtime.mutes.refusal(event.player.uniqueId, event.message) ?: return
        event.isCancelled = true
        line.send(event.player, refusal)
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onSign(event: SignChangeEvent) {
        if (event.lines.all { it.isNullOrBlank() }) return
        if (refused(event.player)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onBook(event: PlayerEditBookEvent) {
        if (!refused(event.player)) return
        event.isCancelled = true
        // The client shows what was typed already.
        event.player.updateInventory()
    }

    /** Taking an item from the anvil under a new name; a repair keeps the old one. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onAnvil(event: InventoryClickEvent) {
        if (event.inventory.type != InventoryType.ANVIL || event.rawSlot != ANVIL_RESULT) return
        val name = nameOf(event.currentItem) ?: return
        val player = event.whoClicked as? Player ?: return
        if (name != nameOf(event.inventory.getItem(0)) && refused(player)) event.isCancelled = true
    }

    private fun refused(player: Player): Boolean {
        val refusal = runtime.mutes.refusal(player.uniqueId) ?: return false
        line.send(player, refusal)
        return true
    }

    private fun nameOf(item: ItemStack?): String? = item?.itemMeta?.takeIf { it.hasDisplayName() }?.displayName

    private companion object {
        const val ANVIL_RESULT = 2
    }
}
