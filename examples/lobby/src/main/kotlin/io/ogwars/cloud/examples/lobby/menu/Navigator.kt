package io.ogwars.cloud.examples.lobby.menu

import io.ogwars.cloud.examples.lobby.Config
import io.ogwars.cloud.examples.lobby.Lobby
import org.bukkit.Location
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack

/** A menu of places in the lobby. Its size, its items and where each leads stand in the config. */
internal class Navigator(
    private val lobby: Lobby,
    config: Config,
    world: World,
) {
    private val title = Config.mini(config.text("title"))
    private val rows = config.number("rows", 1..MOST_ROWS)
    private val places =
        config.parts("places").values.map {
            Place(it.number("slot", 0 until rows * ROW), it.item(), it.place("to", world))
        }

    fun open(player: Player) {
        val menu = Menu(lobby, title, rows)
        places.forEach { place ->
            menu.put(place.slot, place.item) {
                player.closeInventory()
                player.teleportAsync(place.to).thenRun {
                    player.playSound(place.to, Sound.ENTITY_PLAYER_TELEPORT, 1f, 1f)
                }
            }
        }
        menu.openFor(player)
    }

    private class Place(
        val slot: Int,
        val item: ItemStack,
        val to: Location,
    )

    private companion object {
        const val MOST_ROWS = 6
    }
}
