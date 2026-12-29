package io.ogwars.cloud.bukkit

import io.ogwars.cloud.node.core.moderation.WritingGuard
import io.ogwars.cloud.node.core.runtime.ServerRuntime
import io.ogwars.cloud.text.RichText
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
import java.util.UUID

/**
 * Asks before others get to read what a player writes: in the chat, with commands for talking, on signs, in books and as
 * names from an anvil. A mute (D-0364) or a chat rule (D-0366) may hold it back. Each of these comes first, so no other
 * plugin passes the text on.
 */
class WritingListener(
    private val runtime: ServerRuntime,
    private val line: BukkitLine,
) : Listener {
    /** Paper asks this event before its own newer one, which then comes cancelled, so older plugins hear nothing either. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onChat(event: AsyncPlayerChatEvent) {
        if (refused(event.player) { said(it, event.message) }) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onCommand(event: PlayerCommandPreprocessEvent) {
        if (refused(event.player) { ran(it, event.message) }) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onSign(event: SignChangeEvent) {
        val written = event.lines.filterNot { it.isNullOrBlank() }
        if (written.isEmpty()) return
        if (refused(event.player) { wrote(it, listOf(written.joinToString(" "))) }) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onBook(event: PlayerEditBookEvent) {
        val book = event.newBookMeta
        if (!refused(event.player) { wrote(it, listOfNotNull(book.title) + book.pages) }) return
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
        if (name == nameOf(event.inventory.getItem(0))) return
        if (refused(player) { wrote(it, listOf(name)) }) event.isCancelled = true
    }

    private fun refused(
        player: Player,
        ask: WritingGuard.(UUID) -> RichText?,
    ): Boolean {
        val refusal = runtime.writing.ask(player.uniqueId) ?: return false
        line.send(player, refusal)
        return true
    }

    private fun nameOf(item: ItemStack?): String? = item?.itemMeta?.takeIf { it.hasDisplayName() }?.displayName

    private companion object {
        const val ANVIL_RESULT = 2
    }
}
