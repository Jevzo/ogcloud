package io.ogwars.cloud.bukkit

import io.ogwars.cloud.npc.NpcPackets
import io.ogwars.cloud.npc.ShownNpc
import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.text.toComponent
import io.ogwars.cloud.text.toLegacy
import com.github.retrooper.packetevents.protocol.entity.data.EntityData
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes
import com.github.retrooper.packetevents.protocol.player.GameMode
import com.github.retrooper.packetevents.protocol.player.TextureProperty
import com.github.retrooper.packetevents.protocol.player.User
import com.github.retrooper.packetevents.protocol.player.UserProfile
import com.github.retrooper.packetevents.protocol.world.Location
import com.github.retrooper.packetevents.util.Vector3d
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityHeadLook
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRotation
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfo
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoRemove
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnLivingEntity
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnPlayer
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import java.util.EnumSet
import java.util.Optional
import java.util.UUID

/** What both PacketEvents lines send alike: the hiding team, turning and removing (D-0137). */
abstract class PacketEventsNpcPackets : NpcPackets<User> {
    override fun prepare(connection: User) =
        connection.sendPacket(
            WrapperPlayServerTeams(
                NpcPackets.TEAM,
                WrapperPlayServerTeams.TeamMode.CREATE,
                WrapperPlayServerTeams.ScoreBoardTeamInfo(
                    Component.empty(),
                    Component.empty(),
                    Component.empty(),
                    WrapperPlayServerTeams.NameTagVisibility.NEVER,
                    WrapperPlayServerTeams.CollisionRule.NEVER,
                    NamedTextColor.WHITE,
                    WrapperPlayServerTeams.OptionData.NONE,
                ),
                emptyList(),
            ),
        )

    override fun look(
        connection: User,
        npc: ShownNpc,
        yaw: Float,
        pitch: Float,
    ) {
        connection.sendPacket(WrapperPlayServerEntityRotation(npc.bodyId, yaw, pitch, true))
        connection.sendPacket(WrapperPlayServerEntityHeadLook(npc.bodyId, yaw))
    }

    override fun despawn(
        connection: User,
        npc: ShownNpc,
    ) = connection.sendPacket(WrapperPlayServerDestroyEntities(*(listOf(npc.bodyId) + npc.lineIds).toIntArray()))

    protected fun joinTeam(npc: ShownNpc) =
        WrapperPlayServerTeams(
            NpcPackets.TEAM,
            WrapperPlayServerTeams.TeamMode.ADD_ENTITIES,
            null as WrapperPlayServerTeams.ScoreBoardTeamInfo?,
            npc.profileName,
        )

    protected fun profile(npc: ShownNpc) =
        UserProfile(
            npc.profileId,
            npc.profileName,
            listOfNotNull(npc.spec.skin?.let { TextureProperty(NpcPackets.TEXTURES, it.texture, it.signature) }),
        )

    protected companion object {
        const val INVISIBLE: Byte = 0x20
        const val FLAGS_INDEX = 0
        const val NAME_INDEX = 2
        const val NAME_VISIBLE_INDEX = 3
    }
}

/** Paper 26.x: unlisted player info, players spawned like any entity, names as components. */
class ModernNpcPackets : PacketEventsNpcPackets() {
    override fun spawn(
        connection: User,
        npc: ShownNpc,
        lines: List<RichText>,
    ) {
        val location = npc.spec.location
        val info = WrapperPlayServerPlayerInfoUpdate.PlayerInfo(profile(npc), false, 0, GameMode.SURVIVAL, null, null)
        connection.sendPacket(
            WrapperPlayServerPlayerInfoUpdate(
                EnumSet.of(
                    WrapperPlayServerPlayerInfoUpdate.Action.ADD_PLAYER,
                    WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LISTED,
                ),
                info,
            ),
        )
        connection.sendPacket(joinTeam(npc))
        val position = Vector3d(location.x, location.y, location.z)
        connection.sendPacket(
            WrapperPlayServerSpawnEntity(
                npc.bodyId,
                Optional.of(npc.profileId),
                EntityTypes.PLAYER,
                position,
                location.pitch,
                location.yaw,
                location.yaw,
                0,
                Optional.empty(),
            ),
        )
        connection.sendPacket(WrapperPlayServerEntityHeadLook(npc.bodyId, location.yaw))
        npc.lineIds.zip(lines).forEachIndexed { index, (id, text) ->
            val at = Vector3d(location.x, location.y + NpcPackets.LINE_HEIGHTS[index], location.z)
            connection.sendPacket(
                WrapperPlayServerSpawnEntity(
                    id,
                    Optional.of(UUID.randomUUID()),
                    EntityTypes.ARMOR_STAND,
                    at,
                    0f,
                    0f,
                    0f,
                    0,
                    Optional.empty(),
                ),
            )
            connection.sendPacket(WrapperPlayServerEntityMetadata(id, line(text)))
        }
    }

    override fun rename(
        connection: User,
        lineId: Int,
        text: RichText,
    ) = connection.sendPacket(WrapperPlayServerEntityMetadata(lineId, line(text)))

    override fun despawn(
        connection: User,
        npc: ShownNpc,
    ) {
        super.despawn(connection, npc)
        connection.sendPacket(WrapperPlayServerPlayerInfoRemove(npc.profileId))
    }

    /** Older clients reach Paper through ViaBackwards on the proxy, which downsamples these colours (D-0204). */
    private fun line(text: RichText): List<EntityData<*>> =
        listOf(
            EntityData(FLAGS_INDEX, EntityDataTypes.BYTE, INVISIBLE),
            EntityData(NAME_INDEX, EntityDataTypes.OPTIONAL_ADV_COMPONENT, Optional.of(text.toComponent())),
            EntityData(NAME_VISIBLE_INDEX, EntityDataTypes.BOOLEAN, true),
        )
}

/** PandaSpigot 1.8.8: listed player info while the skin loads, the 1.8 spawn packets, names as legacy text. */
class LegacyNpcPackets : PacketEventsNpcPackets() {
    override fun spawn(
        connection: User,
        npc: ShownNpc,
        lines: List<RichText>,
    ) {
        val location = npc.spec.location
        connection.sendPacket(
            WrapperPlayServerPlayerInfo(WrapperPlayServerPlayerInfo.Action.ADD_PLAYER, playerData(npc)),
        )
        connection.sendPacket(joinTeam(npc))
        val at = Location(location.x, location.y, location.z, location.yaw, location.pitch)
        connection.sendPacket(WrapperPlayServerSpawnPlayer(npc.bodyId, npc.profileId, at, emptyList()))
        connection.sendPacket(WrapperPlayServerEntityHeadLook(npc.bodyId, location.yaw))
        npc.lineIds.zip(lines).forEachIndexed { index, (id, text) ->
            val position = Vector3d(location.x, location.y + NpcPackets.LINE_HEIGHTS[index], location.z)
            connection.sendPacket(
                WrapperPlayServerSpawnLivingEntity(
                    id,
                    UUID.randomUUID(),
                    EntityTypes.ARMOR_STAND,
                    position,
                    0f,
                    0f,
                    0f,
                    Vector3d.zero(),
                    line(text),
                ),
            )
        }
    }

    override fun rename(
        connection: User,
        lineId: Int,
        text: RichText,
    ) = connection.sendPacket(WrapperPlayServerEntityMetadata(lineId, line(text)))

    override fun unlist(
        connection: User,
        npc: ShownNpc,
    ) = connection.sendPacket(
        WrapperPlayServerPlayerInfo(WrapperPlayServerPlayerInfo.Action.REMOVE_PLAYER, playerData(npc)),
    )

    private fun playerData(npc: ShownNpc) =
        WrapperPlayServerPlayerInfo.PlayerData(null, profile(npc), GameMode.SURVIVAL, 0)

    /** 1.8 has no components in metadata: names are `§`-coded strings with the nearest colours (D-0204). */
    private fun line(text: RichText): List<EntityData<*>> =
        listOf(
            EntityData(FLAGS_INDEX, EntityDataTypes.BYTE, INVISIBLE),
            EntityData(NAME_INDEX, EntityDataTypes.STRING, text.toLegacy()),
            EntityData(NAME_VISIBLE_INDEX, EntityDataTypes.BYTE, 1.toByte()),
        )
}
