package io.ogwars.cloud.node.core.format

import io.ogwars.cloud.text.Color
import io.ogwars.cloud.text.RichText
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** How a team shows its members: its prefix and the colour of their names, nearest named on the client. */
data class TeamLook(
    val prefix: RichText,
    val nameColor: Color?,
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

    data class Leave(
        override val team: String,
        val entry: String,
    ) : TeamChange

    data class Remove(
        override val team: String,
    ) : TeamChange
}

/**
 * Tablist teams as packets, for servers without per-player scoreboards: each viewer's teams live only in their client,
 * and this remembers what each client holds; the platform turns each change into its packet. Any thread may call it.
 */
class PacketTeams<P>(
    private val idOf: (P) -> UUID,
    private val send: (P, TeamChange) -> Unit,
) : TeamBoards<P> {
    /** One viewer's client: each team's look, and the team of each entry. */
    private class Board {
        val looks = HashMap<String, TeamLook>()
        val teamOf = HashMap<String, String>()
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
        val look = TeamLook(prefix, nameColor)
        synchronized(board) {
            leave(viewer, board, entry)
            when (board.looks[team]) {
                null -> {
                    send(viewer, TeamChange.Create(team, look, entry))
                }

                look -> {
                    send(viewer, TeamChange.Join(team, entry))
                }

                else -> {
                    send(viewer, TeamChange.Update(team, look))
                    send(viewer, TeamChange.Join(team, entry))
                }
            }
            board.looks[team] = look
            board.teamOf[entry] = team
        }
    }

    override fun leave(
        viewer: P,
        entry: String,
    ) {
        val board = boards[idOf(viewer)] ?: return
        synchronized(board) { leave(viewer, board, entry) }
    }

    override fun close(viewer: P) {
        boards.remove(idOf(viewer))?.let { removeAll(viewer, it) }
    }

    override fun forget(viewer: P) {
        boards.remove(idOf(viewer))
    }

    private fun leave(
        viewer: P,
        board: Board,
        entry: String,
    ) {
        val team = board.teamOf.remove(entry) ?: return
        send(viewer, TeamChange.Leave(team, entry))
    }

    private fun removeAll(
        viewer: P,
        board: Board,
    ) = synchronized(board) { board.looks.keys.forEach { send(viewer, TeamChange.Remove(it)) } }
}
