package io.ogwars.cloud.bukkit

import io.ogwars.cloud.node.core.visibility.Visibility
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.EntityTargetEvent
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.player.PlayerCommandPreprocessEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerPickupItemEvent
import org.bukkit.event.player.PlayerQuitEvent
import java.util.UUID

/**
 * What would tell of a hidden moderator without their doing (D-0363): messages about them, plates and tripwires, items
 * that vanish, mobs that turn to them, and the harm that would end in a death. What they do themselves stays theirs.
 * Most come late, so that no other plugin puts back what was taken out.
 */
class HiddenListener(
    private val visibility: Visibility,
    private val toNobody: (UUID, String) -> String?,
) : Listener {
    /** Before other plugins answer the command themselves. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onWhisper(event: PlayerCommandPreprocessEvent) {
        toNobody(event.player.uniqueId, event.message)?.let { event.message = it }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onJoin(event: PlayerJoinEvent) {
        if (hides(event.player)) event.joinMessage = null
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onQuit(event: PlayerQuitEvent) {
        if (hides(event.player)) event.quitMessage = null
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onDeath(event: PlayerDeathEvent) {
        if (hides(event.entity)) event.deathMessage = null
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onDamage(event: EntityDamageEvent) {
        if (hides(event.entity) && event.cause.name !in DEADLY_ANYWAY) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onTarget(event: EntityTargetEvent) {
        if (hides(event.target)) event.isCancelled = true
    }

    /** Pressure plates, tripwires and trampled fields. */
    @EventHandler(priority = EventPriority.HIGHEST)
    fun onStep(event: PlayerInteractEvent) {
        if (event.action == Action.PHYSICAL && hides(event.player)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onPickup(event: PlayerPickupItemEvent) {
        if (hides(event.player)) event.isCancelled = true
    }

    private fun hides(entity: Entity?): Boolean = entity is Player && visibility.isHidden(entity.uniqueId)

    private companion object {
        /** By name, since 1.8 has no KILL: whoever falls out of the world would fall for ever. */
        val DEADLY_ANYWAY = setOf("VOID", "SUICIDE", "KILL")
    }
}
