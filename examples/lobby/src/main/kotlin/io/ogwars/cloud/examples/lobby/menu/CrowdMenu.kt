package io.ogwars.cloud.examples.lobby.menu

import io.ogwars.cloud.examples.lobby.Lobby
import io.ogwars.cloud.examples.lobby.look.Shown
import org.bukkit.Material
import org.bukkit.entity.Player

/** Whom to see: everybody, friends and the party, VIPs or nobody. */
internal class CrowdMenu(
    private val lobby: Lobby,
) {
    fun open(
        player: Player,
        now: Shown,
        choose: (Shown) -> Unit,
    ) {
        val menu = Menu(lobby, lobby.texts.of("players"), ROWS)
        LOOKS.entries.forEachIndexed { index, (shown, look) ->
            val item = lobby.item(look, "players.${shown.name.lowercase()}").glint(shown == now)
            menu.put(ROW + 1 + index * 2, item) {
                player.closeInventory()
                choose(shown)
            }
        }
        menu.openFor(player)
    }

    private companion object {
        const val ROWS = 3
        val LOOKS =
            mapOf(
                Shown.EVERYBODY to Material.LIME_DYE,
                Shown.FRIENDS to Material.PINK_DYE,
                Shown.VIPS to Material.YELLOW_DYE,
                Shown.NOBODY to Material.GRAY_DYE,
            )
    }
}
