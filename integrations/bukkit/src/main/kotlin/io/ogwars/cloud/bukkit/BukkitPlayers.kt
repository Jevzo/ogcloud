package io.ogwars.cloud.bukkit

import io.ogwars.cloud.node.core.format.TablistPlayers
import org.bukkit.Server
import org.bukkit.entity.Player

/** A Bukkit server's players for the rank tablist. */
class BukkitPlayers(
    private val server: Server,
) : TablistPlayers<Player> {
    override fun online(): Collection<Player> = server.onlinePlayers

    override fun id(player: Player) = player.uniqueId

    override fun name(player: Player): String = player.name
}
