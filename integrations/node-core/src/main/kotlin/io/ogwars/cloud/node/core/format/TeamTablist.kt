package io.ogwars.cloud.node.core.format

import io.ogwars.cloud.node.core.permission.Rank
import io.ogwars.cloud.node.core.text.StoredTexts
import io.ogwars.cloud.node.core.visibility.Visibility
import io.ogwars.cloud.text.Color
import io.ogwars.cloud.text.Placeholders
import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.text.colorOf
import java.util.UUID

/**
 * The teams each viewer's tablist shows players in: a scoreboard per player on 1.8.8, team packets everywhere else.
 */
interface TeamBoards<P> {
    /** [viewer] gets an empty board of its own. */
    fun open(viewer: P)

    /** On [viewer]'s board, [entry] joins [team], shown with [prefix] and named in [nameColor]. */
    fun place(
        viewer: P,
        entry: String,
        team: String,
        prefix: RichText,
        nameColor: Color?,
    )

    /** [entry] left the server or has no rank any more. */
    fun leave(
        viewer: P,
        entry: String,
    )

    /** True once after the game let go of [entry], whom [viewer] sees in no team since. */
    fun released(
        viewer: P,
        entry: String,
    ): Boolean = false

    /** [viewer] sees the server's own board again. */
    fun close(viewer: P)

    /** [viewer] left the server. */
    fun forget(viewer: P) = Unit
}

/** A platform's players as the tablist needs them. */
interface TablistPlayers<P> {
    fun online(): Collection<P>

    fun id(player: P): UUID

    fun name(player: P): String
}

/**
 * Tablist names by rank, as v1: every player has a board of their own with one team per permission group, so the
 * tablist sorts by weight and shows each group's prefix and the colour its name format shows names in (D-0206).
 * Nobody is told of players they cannot see (D-0363). Synchronized, as region-threaded servers call it from players'
 * regions and switch it from elsewhere.
 */
class TeamTablist<P>(
    private val players: TablistPlayers<P>,
    private val boards: TeamBoards<P>,
    private val texts: StoredTexts,
    private val visibility: () -> Visibility,
    private val rankOf: (UUID) -> Rank?,
) {
    @Volatile
    var enabled = false
        private set

    @Synchronized
    fun enable(on: Boolean) {
        if (on == enabled) return
        enabled = on
        if (on) players.online().forEach(::show) else players.online().forEach(boards::close)
    }

    /** A joining player sees everyone's teams, and everyone sees theirs. */
    @Synchronized
    fun show(player: P) {
        if (!enabled) return
        boards.open(player)
        players.online().forEach { place(player, it) }
        others(player).forEach { place(it, player) }
    }

    /** A player's rank changed: their entry moves to the new team on every board, and they may see others now. */
    @Synchronized
    fun refresh(player: P) {
        if (!enabled) return
        (others(player) + player).forEach { place(it, player) }
        others(player).filter { visibility().isHidden(players.id(it)) }.forEach { place(player, it) }
    }

    /** Gives players back their rank's team once a game took them out of its own; no event tells of it. */
    @Synchronized
    fun settle() {
        if (!enabled) return
        val online = players.online()
        online.forEach { player ->
            val name = players.name(player)
            online.filter { boards.released(it, name) }.forEach { place(it, player) }
        }
    }

    @Synchronized
    fun remove(player: P) {
        boards.forget(player)
        if (enabled) others(player).forEach { boards.leave(it, players.name(player)) }
    }

    private fun place(
        viewer: P,
        player: P,
    ) {
        val name = players.name(player)
        val group = rankOf(players.id(player))?.group
        if (group == null || !visibility().sees(players.id(viewer), players.id(player))) {
            boards.leave(viewer, name)
            return
        }
        boards.place(
            viewer,
            name,
            Tablist.teamName(group),
            texts.parse(group.tabPrefix),
            texts.parse(group.nameFormat).colorOf(Placeholders.NAME),
        )
    }

    private fun others(player: P): List<P> {
        val id = players.id(player)
        return players.online().filter { players.id(it) != id }
    }
}
