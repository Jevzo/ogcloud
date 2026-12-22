package io.ogwars.cloud.bukkit

import io.ogwars.cloud.node.core.format.TablistPlayers
import io.ogwars.cloud.node.core.format.TeamBoards
import io.ogwars.cloud.text.Color
import io.ogwars.cloud.text.RichText
import org.bukkit.Server
import org.bukkit.entity.Player

/** A Bukkit server's players for the rank tablist. */
class BukkitPlayers(
    private val server: Server,
) : TablistPlayers<Player> {
    override fun online(): Collection<Player> = server.onlinePlayers

    override fun id(player: Player) = player.uniqueId

    override fun name(player: Player): String = player.name
}

/** A scoreboard per player, as v1, on Paper and PandaSpigot; runs on the server thread. */
class ScoreboardBoards(
    private val server: Server,
    private val line: BukkitLine,
) : TeamBoards<Player> {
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
