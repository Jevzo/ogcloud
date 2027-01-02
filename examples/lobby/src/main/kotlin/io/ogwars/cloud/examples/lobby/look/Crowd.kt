package io.ogwars.cloud.examples.lobby.look

import io.ogwars.cloud.examples.api.Person
import io.ogwars.cloud.examples.lobby.Lobby
import org.bukkit.entity.Player
import java.util.UUID

/** Whom a player sees in the lobby. */
internal enum class Shown {
    EVERYBODY,
    FRIENDS,
    VIPS,
    NOBODY,
    ;

    companion object {
        /** As it stands in the database, where a later version may have put more. */
        fun named(name: String): Shown = entries.find { it.name == name } ?: EVERYBODY
    }
}

/** Hides players from those who do not want to see them. Moderators who hide stay hidden, whatever is chosen here. */
internal class Crowd(
    private val lobby: Lobby,
) {
    private val choices = mutableMapOf<UUID, Shown>()

    /** Friends and party members of those who want to see only them. */
    private val circles = mutableMapOf<UUID, Set<UUID>>()

    fun of(player: Player): Shown = choices[player.uniqueId] ?: Shown.EVERYBODY

    fun choose(
        player: Player,
        shown: Shown,
    ) {
        choices[player.uniqueId] = shown
        if (shown == Shown.FRIENDS) loadCircle(player) else circles -= player.uniqueId
        show(player)
    }

    fun arrived(player: Player) = lobby.server.onlinePlayers.forEach { show(it, player) }

    fun left(player: UUID) {
        choices -= player
        circles -= player
    }

    /** Friendships and parties change while one is here. */
    fun refresh() =
        lobby.server.onlinePlayers
            .filter { of(it) == Shown.FRIENDS }
            .forEach(::loadCircle)

    private fun loadCircle(player: Player) {
        val friends = lobby.network.friends.of(player.uniqueId)
        val party = lobby.network.parties.of(player.uniqueId)
        lobby.quietly(
            player,
            friends.thenCombine(party) { all, mine -> all + mine.map { it.members }.orElse(emptyList()) },
        ) {
            circles[player.uniqueId] = it.mapTo(HashSet(), Person::id)
            show(player)
        }
    }

    private fun show(viewer: Player) = lobby.server.onlinePlayers.forEach { show(viewer, it) }

    private fun show(
        viewer: Player,
        other: Player,
    ) {
        if (viewer === other) return
        if (wanted(viewer, other)) viewer.showPlayer(lobby.plugin, other) else viewer.hidePlayer(lobby.plugin, other)
    }

    private fun wanted(
        viewer: Player,
        other: Player,
    ) = when (of(viewer)) {
        Shown.EVERYBODY -> true
        Shown.FRIENDS -> other.uniqueId in circles[viewer.uniqueId].orEmpty()
        Shown.VIPS -> other.hasPermission("lobby.vip")
        Shown.NOBODY -> false
    }
}
