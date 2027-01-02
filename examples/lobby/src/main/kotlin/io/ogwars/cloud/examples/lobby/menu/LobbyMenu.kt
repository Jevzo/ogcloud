package io.ogwars.cloud.examples.lobby.menu

import io.ogwars.cloud.examples.lobby.Lobby
import org.bukkit.Material
import org.bukkit.entity.Player

/** All running lobbies, to change from one to another. */
internal class LobbyMenu(
    private val lobby: Lobby,
) {
    fun open(player: Player): Unit =
        lobby.then(player, lobby.places.all()) { places ->
            val here = lobby.ogcloud.serverId
            // Ids carry the time they were made at, so the oldest lobby is the first one in every lobby's menu.
            val lobbies = places.filter { it.group == lobby.ogcloud.groupId }.sortedBy { it.serverId }.take(MOST)
            val menu = Menu(lobby, lobby.texts.of("lobbies"), (lobbies.size + ROW - 1) / ROW + 2)
            lobbies.forEachIndexed { index, place ->
                val isHere = place.serverId == here
                val key = if (isHere) "lobbies.here" else "lobbies.other"
                val item =
                    lobby
                        .item(
                            if (isHere) Material.LIME_CONCRETE else Material.SNOW_BLOCK,
                            key,
                            "number" to index + 1,
                            "players" to place.players,
                            "slots" to place.slots,
                        ).glint(isHere)
                menu.put(ROW + index, item) {
                    player.closeInventory()
                    if (isHere) return@put
                    lobby.ogcloud.transferPlayer(player.uniqueId, place.serverId).whenComplete { _, error ->
                        if (error != null) lobby.tell(player, "lobbies.failed")
                    }
                }
            }
            menu.openFor(player)
        }

    private companion object {
        const val MOST = 4 * ROW
    }
}
