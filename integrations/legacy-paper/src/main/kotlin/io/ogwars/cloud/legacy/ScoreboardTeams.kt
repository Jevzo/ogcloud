package io.ogwars.cloud.legacy

import io.ogwars.cloud.node.core.format.TeamBoards
import io.ogwars.cloud.text.Color
import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.text.legacyTeamPrefix
import org.bukkit.Server
import org.bukkit.entity.Player
import org.bukkit.scoreboard.Scoreboard
import java.util.UUID

/**
 * A scoreboard per player for the rank tablist, as v1; runs on the server thread. A board that a plugin gives a player
 * instead is left alone: the main one, for example, is saved with the world.
 */
internal class ScoreboardTeams(
    private val server: Server,
) : TeamBoards<Player> {
    private val boards = mutableMapOf<UUID, Scoreboard>()

    override fun open(viewer: Player) {
        val board = server.scoreboardManager.newScoreboard
        boards[viewer.uniqueId] = board
        viewer.scoreboard = board
    }

    /** 1.8 colours a name with the prefix's last code, so the name's colour goes last (D-0204). */
    override fun place(
        viewer: Player,
        entry: String,
        team: String,
        prefix: RichText,
        nameColor: Color?,
    ) {
        val board = boards[viewer.uniqueId] ?: return
        board.getEntryTeam(entry)?.removeEntry(entry)
        val joined = board.getTeam(team) ?: board.registerNewTeam(team)
        joined.prefix = legacyTeamPrefix(prefix, nameColor)
        joined.addEntry(entry)
    }

    override fun leave(
        viewer: Player,
        entry: String,
    ) {
        boards[viewer.uniqueId]?.getEntryTeam(entry)?.removeEntry(entry)
    }

    override fun close(viewer: Player) {
        val board = boards.remove(viewer.uniqueId)
        if (viewer.scoreboard == board) viewer.scoreboard = server.scoreboardManager.mainScoreboard
    }

    override fun forget(viewer: Player) {
        boards.remove(viewer.uniqueId)
    }
}
