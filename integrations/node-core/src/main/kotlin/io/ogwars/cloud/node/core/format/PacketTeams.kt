package io.ogwars.cloud.node.core.format

import io.ogwars.cloud.text.Color
import io.ogwars.cloud.text.NamedColor
import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.text.nearestLegacy
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** How a team shows its members: its prefix and the colour of their names. */
data class TeamLook(
    val prefix: RichText,
    val nameColor: NamedColor,
)

/** One team change sent to one client. */
sealed interface TeamChange {
    val team: String

    data class Create(
        override val team: String,
        val look: TeamLook,
        val entry: String,
    ) : TeamChange

    data class Update(
        override val team: String,
        val look: TeamLook,
    ) : TeamChange

    data class Join(
        override val team: String,
        val entry: String,
    ) : TeamChange

    data class Remove(
        override val team: String,
    ) : TeamChange
}

/**
 * Tablist teams as packets, without the server's scoreboards: each viewer's teams live only in their client, and the
 * platform turns each change into its packet. Any thread may call it.
 *
 * Clients disconnect when told to take a player out of a team they are not in by then, so nobody is ever taken out:
 * joining a team leaves the last one. For the same reason a player in a team of the game's own, asked of [inGameTeam], is
 * left there, or the game's removal would do it; its colour and order win (D-0326).
 */
class PacketTeams<P>(
    private val idOf: (P) -> UUID,
    private val inGameTeam: (viewer: P, entry: String) -> Boolean,
    private val send: (P, TeamChange) -> Unit,
) : TeamBoards<P> {
    /** One viewer's client: each rank team's look, and the players the game had in a team of its own. */
    private class Board {
        val looks = HashMap<String, TeamLook>()
        val inGame = HashSet<String>()
    }

    private val boards = ConcurrentHashMap<UUID, Board>()

    override fun open(viewer: P) {
        boards.put(idOf(viewer), Board())?.let { removeAll(viewer, it) }
    }

    override fun place(
        viewer: P,
        entry: String,
        team: String,
        prefix: RichText,
        nameColor: Color?,
    ) {
        val board = boards[idOf(viewer)] ?: return
        // Teams take no colour but the named ones (D-0206). A name format that shows none means white, as names show
        // without a colour, so a team whose format lost its colour drops the old one.
        val look = TeamLook(prefix, nameColor?.nearestLegacy() ?: NamedColor.WHITE)
        synchronized(board) {
            if (inGameTeam(viewer, entry)) {
                board.inGame += entry
                return
            }
            val known = board.looks.put(team, look)
            if (known == null) {
                send(viewer, TeamChange.Create(team, look, entry))
                return
            }
            if (known != look) send(viewer, TeamChange.Update(team, look))
            send(viewer, TeamChange.Join(team, entry))
        }
    }

    override fun released(
        viewer: P,
        entry: String,
    ): Boolean {
        val board = boards[idOf(viewer)] ?: return false
        synchronized(board) {
            if (!inGameTeam(viewer, entry)) return board.inGame.remove(entry)
            board.inGame += entry
            return false
        }
    }

    override fun leave(
        viewer: P,
        entry: String,
    ) {
        val board = boards[idOf(viewer)] ?: return
        synchronized(board) { board.inGame -= entry }
    }

    override fun close(viewer: P) {
        boards.remove(idOf(viewer))?.let { removeAll(viewer, it) }
    }

    override fun forget(viewer: P) {
        boards.remove(idOf(viewer))
    }

    private fun removeAll(
        viewer: P,
        board: Board,
    ) = synchronized(board) { board.looks.keys.forEach { send(viewer, TeamChange.Remove(it)) } }
}
