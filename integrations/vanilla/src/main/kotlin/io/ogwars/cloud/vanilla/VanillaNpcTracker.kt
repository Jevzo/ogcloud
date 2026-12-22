package io.ogwars.cloud.vanilla

import io.ogwars.cloud.npc.NpcHub
import io.ogwars.cloud.npc.NpcLocation
import io.ogwars.cloud.npc.NpcPlaces
import io.ogwars.cloud.npc.NpcViewer
import net.minecraft.core.registries.Registries
import net.minecraft.resources.Identifier
import net.minecraft.resources.ResourceKey
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import java.util.UUID

/**
 * Tells the NPC hub where players are (D-0136), as Paper's move events do, and moves them for `/ogcloud npc`. Worlds
 * are named by their dimension, such as `minecraft:overworld`. Runs on the server thread only.
 */
class VanillaNpcTracker(
    private val server: MinecraftServer,
    private val players: OnlinePlayers,
    private val hub: NpcHub<ServerPlayer>,
) : NpcPlaces {
    private val seen = HashMap<UUID, NpcLocation>()

    fun joined(player: ServerPlayer) = show(player)

    /** The new player object after a respawn, whose client dropped every NPC. */
    fun respawned(player: ServerPlayer) {
        seen[player.uuid] = player.npcLocation()
        hub.reset(NpcViewer(player.uuid, player.npcLocation(), player))
    }

    fun left(player: ServerPlayer) {
        seen.remove(player.uuid)
        hub.left(player.uuid)
    }

    /** Once a tick: everyone who moved or turned since the last one. */
    fun tick() = players.online().forEach { if (seen[it.uuid] != it.npcLocation()) show(it) }

    override fun location(player: UUID): NpcLocation? = players[player]?.npcLocation()

    override fun teleport(
        player: UUID,
        location: NpcLocation,
    ): Boolean {
        val online = players[player] ?: return false
        val key =
            Identifier.tryParse(location.world)?.let { ResourceKey.create(Registries.DIMENSION, it) } ?: return false
        val level = server.getLevel(key) ?: return false
        return online.teleportTo(
            level,
            location.x,
            location.y,
            location.z,
            emptySet(),
            location.yaw,
            location.pitch,
            true,
        )
    }

    private fun show(player: ServerPlayer) {
        val at = player.npcLocation()
        seen[player.uuid] = at
        hub.moved(NpcViewer(player.uuid, at, player))
    }

    private fun ServerPlayer.npcLocation() =
        NpcLocation(level().dimension().identifier().toString(), x, y, z, yRot, xRot)
}
