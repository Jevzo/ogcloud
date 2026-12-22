package io.ogwars.cloud.paper

import io.ogwars.cloud.node.core.format.PacketTeams
import io.ogwars.cloud.node.core.format.TeamChange
import io.ogwars.cloud.node.core.format.TeamLook
import io.ogwars.cloud.text.toComponent
import com.github.retrooper.packetevents.PacketEvents
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams.CollisionRule
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams.NameTagVisibility
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams.OptionData
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams.ScoreBoardTeamInfo
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams.TeamMode
import net.kyori.adventure.text.Component
import org.bukkit.entity.Player

/** Folia refuses every scoreboard call, so its tablist teams go out as PacketEvents packets (D-0135). */
internal fun foliaTeams() =
    PacketTeams<Player>(Player::getUniqueId) { player, change ->
        PacketEvents.getAPI().playerManager.sendPacket(player, change.packet())
    }

// Packets that only change members carry no team look.
private val NO_INFO: ScoreBoardTeamInfo? = null

/** The packet for a change; teams look as Bukkit registers them: nametags shown, friendly fire on. */
private fun TeamChange.packet(): WrapperPlayServerTeams =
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
    look.prefix.toComponent(),
    Component.empty(),
    NameTagVisibility.ALWAYS,
    CollisionRule.ALWAYS,
    teamColor(look.nameColor),
    OptionData.ALL,
)
