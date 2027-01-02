package io.ogwars.cloud.examples.lobby.cosmetic

import org.bukkit.Location
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import java.util.UUID

/** What belongs to a player and stands in the world: whoever sees the player sees it, and nobody else. */
internal class Companions(
    private val plugin: Plugin,
) {
    private val of = mutableMapOf<UUID, MutableSet<Entity>>()

    fun <T : Entity> add(
        owner: Player,
        at: Location,
        type: Class<T>,
        prepare: (T) -> Unit,
    ): T {
        val entity =
            at.world.spawn(at, type) {
                it.isVisibleByDefault = false
                it.isPersistent = false
                it.isInvulnerable = true
                it.isSilent = true
                prepare(it)
            }
        of.getOrPut(owner.uniqueId, ::mutableSetOf) += entity
        show(owner, listOf(entity))
        return entity
    }

    fun remove(
        owner: UUID,
        entity: Entity,
    ) {
        entity.remove()
        of[owner]?.let {
            it -= entity
            if (it.isEmpty()) of -= owner
        }
    }

    /** Again every second: who sees whom changes, and moderators hide. */
    fun refresh() {
        of.values.forEach { it.removeIf { entity -> !entity.isValid } }
        of.values.removeIf(Set<Entity>::isEmpty)
        of.forEach { (owner, entities) -> plugin.server.getPlayer(owner)?.let { show(it, entities) } }
    }

    private fun show(
        owner: Player,
        entities: Collection<Entity>,
    ) = plugin.server.onlinePlayers.forEach { viewer ->
        val seen = viewer.canSee(owner)
        entities.forEach { if (seen) viewer.showEntity(plugin, it) else viewer.hideEntity(plugin, it) }
    }
}

/** Those close by who see this player, themselves included. */
internal fun Player.witnesses(): List<Player> =
    world.getNearbyPlayers(location, CLOSE) { it === this || it.canSee(this) }.toList()

private const val CLOSE = 40.0
