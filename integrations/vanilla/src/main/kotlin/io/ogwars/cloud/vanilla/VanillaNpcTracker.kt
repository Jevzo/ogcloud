package io.ogwars.cloud.vanilla

import io.ogwars.cloud.node.core.world.PlayerPlaces
import io.ogwars.cloud.node.core.world.Position
import io.ogwars.cloud.npc.NpcHub
import io.ogwars.cloud.npc.NpcViewer
import net.minecraft.core.registries.Registries
import net.minecraft.resources.ResourceKey
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import java.util.UUID

/**
 * Tells the NPC hub where players are (D-0136), as Paper's move events do, and moves them for `/ogcloud npc`. Worlds
 * go by Paper's names (D-0270). Runs on the server thread only.
 */
class VanillaNpcTracker(
    private val server: MinecraftServer,
    private val players: OnlinePlayers,
    private val hub: NpcHub<ServerPlayer>,
) : PlayerPlaces {
    private val seen = HashMap<UUID, Position>()

    fun joined(player: ServerPlayer) = show(player)

    /** The new player object after a respawn, whose client dropped every NPC. */
    fun respawned(player: ServerPlayer) {
        seen[player.uuid] = player.standing()
        hub.reset(NpcViewer(player.uuid, player.standing(), player))
    }

    fun left(player: ServerPlayer) {
        seen.remove(player.uuid)
        hub.left(player.uuid)
    }

    /** Once a tick: everyone who moved or turned since the last one. */
    fun tick() = players.online().forEach { if (seen[it.uuid] != it.standing()) show(it) }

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

    private fun show(player: ServerPlayer) {
        val at = player.standing()
        seen[player.uuid] = at
        hub.moved(NpcViewer(player.uuid, at, player))
    }

    private fun ServerPlayer.standing() =
        Position(WorldNames.name(level().dimension().identifier()), x, y, z, yRot, xRot)
}
