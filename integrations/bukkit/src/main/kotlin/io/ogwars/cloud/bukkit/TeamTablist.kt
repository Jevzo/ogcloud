package io.ogwars.cloud.bukkit

import io.ogwars.cloud.node.core.format.Tablist
import io.ogwars.cloud.node.core.permission.Rank
import io.ogwars.cloud.node.core.text.StoredTexts
import io.ogwars.cloud.text.Placeholders
import io.ogwars.cloud.text.colorOf
import org.bukkit.Server
import org.bukkit.entity.Player
import java.util.UUID

/**
 * Tablist names by rank, as v1: every player has a board of their own with one team per permission group, so the
 * tablist sorts by weight and shows each group's prefix and the colour its name format shows names in (D-0206).
 * Synchronized, as Folia calls it from the player's region and turns it on or off from the global region.
 */
class TeamTablist(
    private val server: Server,
    private val boards: TeamBoards,
    private val texts: StoredTexts,
    private val rankOf: (UUID) -> Rank?,
) {
    @Volatile
    var enabled = false
        private set

    @Synchronized
    fun enable(on: Boolean) {
        if (on == enabled) return
        enabled = on
        if (on) server.onlinePlayers.forEach(::show) else server.onlinePlayers.forEach(boards::close)
    }

    /** A joining player sees everyone's teams, and everyone sees theirs. */
    @Synchronized
    fun show(player: Player) {
        if (!enabled) return
        boards.open(player)
        server.onlinePlayers.forEach { place(player, it) }
        others(player).forEach { place(it, player) }
    }

    /** A player's rank changed: their entry moves to the new team on every board. */
    @Synchronized
    fun refresh(player: Player) {
        if (!enabled) return
        (others(player) + player).forEach { place(it, player) }
    }

    @Synchronized
    fun remove(player: Player) {
        boards.forget(player)
        others(player).forEach { boards.leave(it, player.name) }
    }

    private fun place(
        viewer: Player,
        player: Player,
    ) {
        val group = rankOf(player.uniqueId)?.group
        if (group == null) {
            boards.leave(viewer, player.name)
            return
        }
        boards.place(
            viewer,
            player.name,
            Tablist.teamName(group),
            texts.parse(group.tabPrefix),
            texts.parse(group.nameFormat).colorOf(Placeholders.NAME),
        )
    }

    private fun others(player: Player) = server.onlinePlayers.filter { it.uniqueId != player.uniqueId }
}
