package io.ogwars.cloud.vanilla

import io.ogwars.cloud.npc.NpcPackets
import io.ogwars.cloud.npc.ShownNpc
import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.vanilla.mixin.ClientboundPlayerInfoUpdatePacketAccessor
import io.ogwars.cloud.vanilla.mixin.ClientboundRotateHeadPacketAccessor
import io.ogwars.cloud.vanilla.mixin.EntityAccessor
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket
import net.minecraft.network.syncher.SynchedEntityData
import net.minecraft.server.level.ServerPlayer
import net.minecraft.util.Mth
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.level.GameType
import net.minecraft.world.phys.Vec3
import net.minecraft.world.scores.PlayerTeam
import net.minecraft.world.scores.Scoreboard
import net.minecraft.world.scores.Team
import java.util.EnumSet
import java.util.Optional
import java.util.UUID

/**
 * NPCs on Fabric and NeoForge through Minecraft's own packets (D-0267): an unlisted fake player and an invisible armor
 * stand per line, as Paper shows them. Older clients reach these servers through ViaBackwards on the proxy (D-0204).
 */
class VanillaNpcPackets : NpcPackets<ServerPlayer> {
    private val team =
        PlayerTeam(Scoreboard(), NpcPackets.TEAM).apply {
            nameTagVisibility = Team.Visibility.NEVER
            collisionRule = Team.CollisionRule.NEVER
        }

    override fun prepare(connection: ServerPlayer) =
        connection.connection.send(ClientboundSetPlayerTeamPacket.createAddOrModifyPacket(team, true))

    override fun spawn(
        connection: ServerPlayer,
        npc: ShownNpc,
        lines: List<RichText>,
    ) {
        val to = connection.connection
        val location = npc.spec.location
        to.send(info(npc))
        to.send(
            ClientboundSetPlayerTeamPacket.createPlayerPacket(
                team,
                npc.profileName,
                ClientboundSetPlayerTeamPacket.Action.ADD,
            ),
        )
        to.send(
            ClientboundAddEntityPacket(
                npc.bodyId,
                npc.profileId,
                location.x,
                location.y,
                location.z,
                location.pitch,
                location.yaw,
                EntityTypes.PLAYER,
                0,
                Vec3.ZERO,
                location.yaw.toDouble(),
            ),
        )
        npc.lineIds.zip(lines).forEachIndexed { index, (id, text) ->
            to.send(
                ClientboundAddEntityPacket(
                    id,
                    UUID.randomUUID(),
                    location.x,
                    location.y + NpcPackets.LINE_HEIGHTS[index],
                    location.z,
                    0f,
                    0f,
                    EntityTypes.ARMOR_STAND,
                    0,
                    Vec3.ZERO,
                    0.0,
                ),
            )
            to.send(line(id, text))
        }
    }

    override fun rename(
        connection: ServerPlayer,
        lineId: Int,
        text: RichText,
    ) = connection.connection.send(line(lineId, text))

    override fun look(
        connection: ServerPlayer,
        npc: ShownNpc,
        yaw: Float,
        pitch: Float,
    ) {
        val to = connection.connection
        to.send(ClientboundMoveEntityPacket.Rot(npc.bodyId, Mth.packDegrees(yaw), Mth.packDegrees(pitch), true))
        // Built on the viewer, the only entity at hand, then pointed at the NPC.
        val head = ClientboundRotateHeadPacket(connection, Mth.packDegrees(yaw))
        (head as ClientboundRotateHeadPacketAccessor).`ogcloud$setEntityId`(npc.bodyId)
        to.send(head)
    }

    override fun despawn(
        connection: ServerPlayer,
        npc: ShownNpc,
    ) {
        val to = connection.connection
        to.send(ClientboundRemoveEntitiesPacket(*(listOf(npc.bodyId) + npc.lineIds).toIntArray()))
        to.send(ClientboundPlayerInfoRemovePacket(listOf(npc.profileId)))
    }

    /** The fake player's profile, never listed, so current clients load its skin without a tab entry. */
    private fun info(npc: ShownNpc): ClientboundPlayerInfoUpdatePacket {
        val actions =
            EnumSet.of(
                ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER,
                ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LISTED,
            )
        val packet = ClientboundPlayerInfoUpdatePacket(actions, emptyList())
        val entry =
            ClientboundPlayerInfoUpdatePacket.Entry(
                npc.profileId,
                GameProfiles.npc(npc.profileId, npc.profileName, npc.spec.skin),
                false,
                0,
                GameType.SURVIVAL,
                null,
                true,
                0,
                null,
            )
        (packet as ClientboundPlayerInfoUpdatePacketAccessor).`ogcloud$setEntries`(listOf(entry))
        return packet
    }

    private fun line(
        id: Int,
        text: RichText,
    ) = ClientboundSetEntityDataPacket(
        id,
        listOf(
            SynchedEntityData.DataValue.create(EntityAccessor.`ogcloud$sharedFlags`(), INVISIBLE),
            SynchedEntityData.DataValue.create(EntityAccessor.`ogcloud$customName`(), Optional.of(text.toMinecraft())),
            SynchedEntityData.DataValue.create(EntityAccessor.`ogcloud$customNameVisible`(), true),
        ),
    )

    private companion object {
        const val INVISIBLE: Byte = 0x20
    }
}
