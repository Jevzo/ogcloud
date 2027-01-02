package io.ogwars.cloud.examples.lobby

import org.bukkit.entity.Player
import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent

internal class LobbyListener(
    private val parts: LobbyParts,
) : Listener {
    /** Before the other plugins, which find the player ready for theirs. */
    @EventHandler(priority = EventPriority.LOWEST)
    fun onJoin(event: PlayerJoinEvent) {
        event.joinMessage(null)
        parts.arrived(event.player)
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        event.quitMessage(null)
        parts.left(event.player)
    }

    /**
     * Refused like every other click on the map, yet what the item in the hand does goes on, unless a door opened.
     * Left clicks do nothing: a hand that opens a door swings too, which counts as one.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    fun onInteract(event: PlayerInteractEvent) {
        if (!event.action.isRightClick || event.useInteractedBlock() != Event.Result.DENY) return
        parts.button(event.item)?.let { parts.press(event.player, it) }
    }

    /** The same from the open inventory. */
    @EventHandler
    fun onClick(event: InventoryClickEvent) {
        val player = event.whoClicked as? Player ?: return
        if (event.clickedInventory != player.inventory) return
        parts.button(event.currentItem)?.let { parts.press(player, it) }
    }
}
