package io.ogwars.cloud.examples.lobby.world

import org.bukkit.World
import org.bukkit.entity.Entity
import java.util.UUID

/** Who changes the map right now, after `/build`. Everybody else leaves it as it is, operators in creative mode included. */
internal class Builders(
    private val worlds: () -> List<World>,
) {
    private val builders = mutableSetOf<UUID>()

    operator fun contains(entity: Entity?) = entity != null && entity.uniqueId in builders

    /** Lets somebody build, or ends it, and answers which of the two. */
    fun toggle(player: UUID): Boolean {
        if (builders.remove(player)) return false
        builders += player
        // From now on the worlds are worth saving, and a pushed template holds what was built.
        worlds().forEach { it.isAutoSave = true }
        return true
    }

    fun left(player: UUID) {
        builders -= player
    }
}
