package io.ogwars.cloud.vanilla

import io.ogwars.cloud.node.core.world.PlayerPlaces
import io.ogwars.cloud.node.core.world.Position
import io.ogwars.cloud.npc.NpcHub
import io.ogwars.cloud.npc.NpcViewer
import io.ogwars.cloud.portal.PortalHub
import io.ogwars.cloud.portal.PortalViewer
import io.ogwars.cloud.portal.PortalWands
import net.minecraft.core.registries.Registries
import net.minecraft.resources.ResourceKey
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import java.util.UUID

/**
 * Tells the NPCs (D-0136) and the portals (D-0361) where players are, as Paper's move events do. Runs on the server
 * thread only.
 */
class VanillaTracker(
    private val players: OnlinePlayers,
    private val npcs: NpcHub<ServerPlayer>,
    private val portals: PortalHub<ServerPlayer>,
    private val wands: PortalWands<ServerPlayer>,
) {
    private val seen = HashMap<UUID, Position>()
    private val put = HashSet<UUID>()

    fun joined(player: ServerPlayer) = show(player)

    /** The new player object after a respawn, whose client dropped whatever it was shown. */
    fun respawned(player: ServerPlayer) {
        val at = player.standing()
        seen[player.uuid] = at
        npcs.reset(NpcViewer(player.uuid, at, player))
        portals.respawned(PortalViewer(player.uuid, at, player.onGround(), player))
    }

    fun teleported(player: ServerPlayer) {
        put += player.uuid
    }

    fun left(player: ServerPlayer) {
        seen.remove(player.uuid)
        put.remove(player.uuid)
        npcs.left(player.uuid)
        wands.left(player.uuid)
        portals.left(player.uuid)
    }

    /** Once a tick: everyone who moved or turned since the last one. */
    fun tick() =
        players.online().forEach {
            val walked = !put.remove(it.uuid)
            if (seen[it.uuid] != it.standing()) show(it, walked)
        }

    private fun show(
        player: ServerPlayer,
        walked: Boolean = true,
    ) {
        val at = player.standing()
        seen[player.uuid] = at
        npcs.moved(NpcViewer(player.uuid, at, player))
        val viewer = PortalViewer(player.uuid, at, player.onGround(), player)
        if (walked) portals.moved(viewer) else portals.teleported(viewer)
    }
}

/** Where players stand and how they are moved; worlds go by Paper's names (D-0270). */
class VanillaPlaces(
    private val server: MinecraftServer,
    private val players: OnlinePlayers,
) : PlayerPlaces {
    override fun position(player: UUID): Position? = players[player]?.standing()

    override fun teleport(
        player: UUID,
        to: Position,
    ): Boolean {
        val online = players[player] ?: return false
        val dimension = WorldNames.dimension(to.world) ?: return false
        val level = server.getLevel(ResourceKey.create(Registries.DIMENSION, dimension)) ?: return false
        return online.teleportTo(
            level,
            to.x,
            to.y,
            to.z,
            emptySet(),
            to.yaw,
            to.pitch,
            true,
        )
    }
}

private fun ServerPlayer.standing() = Position(WorldNames.of(level()), x, y, z, yRot, xRot)
