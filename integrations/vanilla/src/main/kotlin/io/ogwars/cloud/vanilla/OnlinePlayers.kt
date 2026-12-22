package io.ogwars.cloud.vanilla

import io.ogwars.cloud.node.core.format.TablistPlayers
import net.minecraft.server.level.ServerPlayer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The players on this server, kept from joins and quits: node-core asks from its own threads, where Minecraft's player
 * list may not be read.
 */
class OnlinePlayers : TablistPlayers<ServerPlayer> {
    private val players = ConcurrentHashMap<UUID, ServerPlayer>()

    fun joined(player: ServerPlayer) {
        players[player.uuid] = player
    }

    fun left(player: ServerPlayer) {
        players.remove(player.uuid)
    }

    operator fun get(player: UUID): ServerPlayer? = players[player]

    val count: Int get() = players.size

    override fun online(): Collection<ServerPlayer> = players.values.toList()

    override fun id(player: ServerPlayer): UUID = player.uuid

    override fun name(player: ServerPlayer): String = player.gameProfile.name()
}
