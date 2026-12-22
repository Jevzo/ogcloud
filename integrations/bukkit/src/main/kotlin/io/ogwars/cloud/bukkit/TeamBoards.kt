package io.ogwars.cloud.bukkit

import io.ogwars.cloud.text.Color
import io.ogwars.cloud.text.RichText
import org.bukkit.Server
import org.bukkit.entity.Player

/**
 * The teams each viewer's tablist shows players in. Bukkit scoreboards on Paper and PandaSpigot; team packets on
 * Folia, which refuses every scoreboard call (D-0135).
 */
interface TeamBoards {
    /** [viewer] gets an empty board of its own. */
    fun open(viewer: Player)

    /** On [viewer]'s board, [entry] joins [team], shown with [prefix] and named in [nameColor]. */
    fun place(
        viewer: Player,
        entry: String,
        team: String,
        prefix: RichText,
        nameColor: Color?,
    )

    fun leave(
        viewer: Player,
        entry: String,
    )

    /** [viewer] sees the server's own board again. */
    fun close(viewer: Player)

    /** [viewer] left the server. */
    fun forget(viewer: Player) = Unit
}

/** A scoreboard per player, as v1; runs on the server thread. */
class ScoreboardBoards(
    private val server: Server,
    private val line: BukkitLine,
) : TeamBoards {
    override fun open(viewer: Player) {
        viewer.scoreboard = server.scoreboardManager.newScoreboard
    }

    override fun place(
        viewer: Player,
        entry: String,
        team: String,
        prefix: RichText,
        nameColor: Color?,
    ) {
        val board = viewer.scoreboard
        board.getEntryTeam(entry)?.removeEntry(entry)
        val joined = board.getTeam(team) ?: board.registerNewTeam(team)
        line.styleTeam(joined, prefix, nameColor)
        joined.addEntry(entry)
    }

    override fun leave(
        viewer: Player,
        entry: String,
    ) {
        viewer.scoreboard.getEntryTeam(entry)?.removeEntry(entry)
    }

    override fun close(viewer: Player) {
        viewer.scoreboard = server.scoreboardManager.mainScoreboard
    }
}
