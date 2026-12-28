package io.ogwars.cloud.paper

import io.ogwars.cloud.node.core.runtime.ServerRuntime
import io.papermc.paper.event.player.PlayerServerFullCheckEvent
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockReceiveGameEvent
import org.bukkit.event.player.PlayerAdvancementDoneEvent

/** What only the current line has that would tell of a hidden moderator, or turn them away (D-0363). */
internal class PaperHiding(
    private val runtime: ServerRuntime,
) : Listener {
    /** They take no place, so a full server takes them, and somebody else in what would have been theirs. */
    @EventHandler(priority = EventPriority.HIGHEST)
    fun onFull(event: PlayerServerFullCheckEvent) {
        val player = event.playerProfile.id ?: return
        if (!event.isAllowed && runtime.admitsPastLimit(player)) event.allow(true)
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onAdvancement(event: PlayerAdvancementDoneEvent) {
        if (runtime.visibility.isHidden(event.player.uniqueId)) event.message(null)
    }

    /** Sculk sensors hear steps. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onVibration(event: BlockReceiveGameEvent) {
        val source = event.entity as? Player ?: return
        if (runtime.visibility.isHidden(source.uniqueId)) event.isCancelled = true
    }
}
