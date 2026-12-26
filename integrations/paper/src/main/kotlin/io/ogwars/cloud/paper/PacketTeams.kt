package io.ogwars.cloud.paper

import io.ogwars.cloud.node.core.format.PacketTeams
import io.ogwars.cloud.node.core.format.TeamChange
import io.ogwars.cloud.node.core.format.TeamLook
import io.ogwars.cloud.text.Color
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

/**
 * Tablist teams go out as PacketEvents packets. Folia refuses every scoreboard call (D-0135), and Paper rebuilds the
 * locator bar of a whole team on each change to it: with 80 players, one join held the server thread for seconds.
 */
internal fun packetTeams(
    folia: Boolean,
    send: (Player, TeamChange) -> Unit = { player, change ->
        PacketEvents.getAPI().playerManager.sendPacket(player, change.packet())
    },
) = PacketTeams(
    Player::getUniqueId,
    // The viewer's own scoreboard, as plugins give players boards of their own; no game has teams on Folia.
    inGameTeam = { viewer, entry -> !folia && viewer.scoreboard.getEntryTeam(entry) != null },
    send,
)

// Packets that only change members carry no team look.
private val NO_INFO: ScoreBoardTeamInfo? = null

/** The packet for a change; teams look as Bukkit registers them: nametags shown, friendly fire on. */
private fun TeamChange.packet(): WrapperPlayServerTeams =
    when (this) {
        is TeamChange.Create -> WrapperPlayServerTeams(team, TeamMode.CREATE, info(team, look), entry)
        is TeamChange.Update -> WrapperPlayServerTeams(team, TeamMode.UPDATE, info(team, look))
        is TeamChange.Join -> WrapperPlayServerTeams(team, TeamMode.ADD_ENTITIES, NO_INFO, entry)
        is TeamChange.Remove -> WrapperPlayServerTeams(team, TeamMode.REMOVE, NO_INFO)
    }

private fun info(
    team: String,
    look: TeamLook,
) = ScoreBoardTeamInfo(
    Component.text(team),
    look.prefix.toComponent(),
    Component.empty(),
    NameTagVisibility.ALWAYS,
    CollisionRule.ALWAYS,
    teamColor(look.nameColor),
    OptionData.ALL,
)

/**
 * The colour a rank team names its members in: the nearest named one, as teams take no other (D-0206). White when the
 * name format shows none, as names show without a colour, so a team whose format lost its colour drops the old one.
 */
internal fun teamColor(nameColor: Color?): NamedTextColor = nameColor?.nearestNamed() ?: NamedTextColor.WHITE
