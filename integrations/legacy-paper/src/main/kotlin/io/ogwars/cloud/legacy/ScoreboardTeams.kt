package io.ogwars.cloud.legacy

import io.ogwars.cloud.node.core.format.TeamBoards
import io.ogwars.cloud.text.Color
import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.text.legacyTeamPrefix
import org.bukkit.Server
import org.bukkit.entity.Player

/** A scoreboard per player for the rank tablist, as v1; runs on the server thread. */
internal class ScoreboardTeams(
    private val server: Server,
) : TeamBoards<Player> {
    override fun open(viewer: Player) {
        viewer.scoreboard = server.scoreboardManager.newScoreboard
    }

    /** 1.8 colours a name with the prefix's last code, so the name's colour goes last (D-0204). */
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
        joined.prefix = legacyTeamPrefix(prefix, nameColor)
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
