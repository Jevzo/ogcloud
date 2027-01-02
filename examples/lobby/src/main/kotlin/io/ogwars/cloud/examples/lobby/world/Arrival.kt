package io.ogwars.cloud.examples.lobby.world

import io.ogwars.cloud.examples.lobby.Config
import io.papermc.paper.event.player.AsyncPlayerSpawnLocationEvent
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerMoveEvent
import org.bukkit.event.player.PlayerRespawnEvent

/** Where players arrive and how: in adventure mode, unharmed, with empty hands. */
internal class Arrival(
    config: Config,
    world: World,
) : Listener {
    private val spawn: Location =
        if (config.has("spawn")) config.place("spawn", world) else world.spawnLocation.toCenterLocation()

    /** Whoever falls below it comes back. */
    private val lowest = config.number("lowest", world.minHeight..world.maxHeight, world.minHeight)

    init {
        world.spawnLocation = spawn
        world.standStill(config.number("time", 0 until DAY, NOON))
        if (config.has("border")) {
            val border = config.place("border", world)
            world.worldBorder.center = border
            world.worldBorder.size = config.part("border").number("size", 1..WIDEST).toDouble()
        }
    }

    @EventHandler
    fun onSpawnLocation(event: AsyncPlayerSpawnLocationEvent) {
        event.spawnLocation = spawn
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onRespawn(event: PlayerRespawnEvent) {
        event.respawnLocation = spawn
    }

    @EventHandler
    fun onMove(event: PlayerMoveEvent) {
        if (event.to.y < lowest && event.to.y < event.from.y) event.player.teleport(spawn)
    }

    fun ready(player: Player) {
        player.gameMode = GameMode.ADVENTURE
        player.inventory.clear()
        player.clearActivePotionEffects()
        player.health = FULL
        player.foodLevel = FULL.toInt()
        player.exp = 0f
        player.level = 0
        player.fireTicks = 0
        player.isCollidable = false
    }

    fun bring(player: Player) {
        player.teleportAsync(spawn)
    }

    private companion object {
        const val DAY = 24_000
        const val NOON = 6_000
        const val WIDEST = 59_999_968
        const val FULL = 20.0
    }
}
