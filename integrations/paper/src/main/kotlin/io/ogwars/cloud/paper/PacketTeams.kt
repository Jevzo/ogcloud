package io.ogwars.cloud.paper

import io.ogwars.cloud.bukkit.TeamBoards
import io.ogwars.cloud.text.Color
import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.text.nearestNamed
import io.ogwars.cloud.text.toComponent
import com.github.retrooper.packetevents.PacketEvents
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams.CollisionRule
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams.NameTagVisibility
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams.OptionData
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams.ScoreBoardTeamInfo
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams.TeamMode
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.entity.Player
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** How a team shows its members: the prefix and the named colour of their names. */
internal data class TeamLook(
    val prefix: Component,
    val color: NamedTextColor,
)

/** One team change sent to one client. */
internal sealed interface TeamChange {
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
 * Tablist teams as packets, for Folia, which refuses every scoreboard call: each viewer's teams live only in their
 * client, and this remembers what each client holds. Any thread may call it (D-0135).
 */
internal class PacketTeams(
    private val send: (Player, TeamChange) -> Unit = { player, change ->
        PacketEvents.getAPI().playerManager.sendPacket(player, change.packet())
    },
) : TeamBoards {
    /** One viewer's client: each team's look, and the team of each entry. */
    private class Board {
        val looks = HashMap<String, TeamLook>()
        val teamOf = HashMap<String, String>()
    }

    private val boards = ConcurrentHashMap<UUID, Board>()

    override fun open(viewer: Player) {
        boards.remove(viewer.uniqueId)?.let { removeAll(viewer, it) }
        boards[viewer.uniqueId] = Board()
    }

    override fun place(
        viewer: Player,
        entry: String,
        team: String,
        prefix: RichText,
        nameColor: Color?,
    ) {
        val board = boards[viewer.uniqueId] ?: return
        // White, as names show without a colour, so a team whose format lost its colour drops the old one.
        val look = TeamLook(prefix.toComponent(), nameColor?.nearestNamed() ?: NamedTextColor.WHITE)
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
        viewer: Player,
        entry: String,
    ) {
        val board = boards[viewer.uniqueId] ?: return
        synchronized(board) { leave(viewer, board, entry) }
    }

    override fun close(viewer: Player) {
        boards.remove(viewer.uniqueId)?.let { removeAll(viewer, it) }
    }

    override fun forget(viewer: Player) {
        boards.remove(viewer.uniqueId)
    }

    private fun leave(
        viewer: Player,
        board: Board,
        entry: String,
    ) {
        val team = board.teamOf.remove(entry) ?: return
        send(viewer, TeamChange.Leave(team, entry))
    }

    private fun removeAll(
        viewer: Player,
        board: Board,
    ) = synchronized(board) { board.looks.keys.forEach { send(viewer, TeamChange.Remove(it)) } }
}

// Packets that only change members carry no team look.
private val NO_INFO: ScoreBoardTeamInfo? = null

/** The packet for a change; teams look as Bukkit registers them: nametags shown, friendly fire on. */
internal fun TeamChange.packet(): WrapperPlayServerTeams =
    when (this) {
        is TeamChange.Create -> WrapperPlayServerTeams(team, TeamMode.CREATE, info(team, look), entry)
        is TeamChange.Update -> WrapperPlayServerTeams(team, TeamMode.UPDATE, info(team, look))
        is TeamChange.Join -> WrapperPlayServerTeams(team, TeamMode.ADD_ENTITIES, NO_INFO, entry)
        is TeamChange.Leave -> WrapperPlayServerTeams(team, TeamMode.REMOVE_ENTITIES, NO_INFO, entry)
        is TeamChange.Remove -> WrapperPlayServerTeams(team, TeamMode.REMOVE, NO_INFO)
    }

private fun info(
    team: String,
    look: TeamLook,
) = ScoreBoardTeamInfo(
    Component.text(team),
    look.prefix,
    Component.empty(),
    NameTagVisibility.ALWAYS,
    CollisionRule.ALWAYS,
    look.color,
    OptionData.ALL,
)
