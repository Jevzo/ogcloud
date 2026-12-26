package io.ogwars.cloud.vanilla

import io.ogwars.cloud.node.core.format.PacketTeams
import io.ogwars.cloud.node.core.format.TeamChange
import io.ogwars.cloud.node.core.format.TeamLook
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.scores.PlayerTeam
import net.minecraft.world.scores.Scoreboard
import java.util.Optional

/** Minecraft keeps one scoreboard for the whole server, so rank teams go to each client as packets (D-0262). */
internal fun vanillaTeams(server: MinecraftServer) =
    PacketTeams<ServerPlayer>(
        ServerPlayer::getUUID,
        inGameTeam = { _, entry -> server.scoreboard.getPlayersTeam(entry) != null },
    ) { player, change -> player.connection.send(change.packet()) }

// Teams only shape the packets; none is ever registered on it.
private val scratch = Scoreboard()

internal fun TeamChange.packet(): ClientboundSetPlayerTeamPacket =
    when (this) {
        is TeamChange.Create -> {
            ClientboundSetPlayerTeamPacket.createAddOrModifyPacket(team(team, look, entry), true)
        }

        is TeamChange.Update -> {
            ClientboundSetPlayerTeamPacket.createAddOrModifyPacket(team(team, look), false)
        }

        is TeamChange.Join -> {
            ClientboundSetPlayerTeamPacket.createPlayerPacket(
                PlayerTeam(scratch, team),
                entry,
                ClientboundSetPlayerTeamPacket.Action.ADD,
            )
        }

        is TeamChange.Remove -> {
            ClientboundSetPlayerTeamPacket.createRemovePacket(PlayerTeam(scratch, team))
        }
    }

// As Bukkit registers a team: nametags shown, friendly fire on, invisible teammates seen.
private fun team(
    name: String,
    look: TeamLook,
    entry: String? = null,
) = PlayerTeam(scratch, name).apply {
    setPlayerPrefix(look.prefix.toMinecraft())
    setColor(Optional.of(look.nameColor.toTeamColor()))
    entry?.let { players.add(it) }
}
