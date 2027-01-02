package io.ogwars.cloud.examples.lobby.look

import io.ogwars.cloud.examples.api.Profile
import io.ogwars.cloud.examples.lobby.Lobby
import io.ogwars.cloud.examples.lobby.grouped
import io.ogwars.cloud.examples.lobby.short
import io.papermc.paper.scoreboard.numbers.NumberFormat
import net.kyori.adventure.text.Component
import org.bukkit.entity.Player
import org.bukkit.scoreboard.Criteria
import org.bukkit.scoreboard.DisplaySlot
import org.bukkit.scoreboard.Scoreboard
import org.bukkit.scoreboard.Team
import java.util.UUID

/** Rank, coins, playtime and friends at the edge of the screen. Its lines stand in the texts. */
internal class Sidebar(
    private val lobby: Lobby,
) {
    private val boards = mutableMapOf<UUID, Board>()

    fun left(player: UUID) {
        boards -= player
    }

    /** One question to the database for everybody here. */
    fun refresh() {
        val players = lobby.server.onlinePlayers.toList()
        if (players.isEmpty()) return
        lobby.network.profiles.of(players.map(Player::getUniqueId)).whenComplete { profiles, error ->
            // Without an answer the old numbers stay.
            if (error == null) players.forEach { player -> profiles[player.uniqueId]?.let { write(player, it) } }
        }
    }

    private fun write(
        player: Player,
        profile: Profile,
    ) = lobby.quietly(player, lobby.names.ofRank(player.uniqueId)) { rank ->
        val lines =
            lobby.texts.lines(
                "sidebar",
                "rank" to rank,
                "coins" to profile.coins.grouped(),
                "playtime" to profile.playtime.short(),
                "online" to profile.friendsOnline,
                "friends" to profile.friends,
            )
        boards.getOrPut(player.uniqueId) { Board(player) }.write(lines)
    }

    /** A scoreboard of a player's own, each line the prefix of a team, so that only what changed is sent. */
    private inner class Board(
        player: Player,
    ) {
        private val board: Scoreboard = lobby.server.scoreboardManager.newScoreboard
        private val objective =
            board.registerNewObjective("sidebar", Criteria.DUMMY, lobby.texts.of("sidebar.title")).apply {
                displaySlot = DisplaySlot.SIDEBAR
                numberFormat(NumberFormat.blank())
            }
        private val lines = mutableListOf<Team>()

        init {
            player.scoreboard = board
        }

        fun write(texts: List<Component>) {
            texts.take(MOST).forEachIndexed { index, text ->
                val line = lines.getOrNull(index) ?: line(index, texts.size).also(lines::add)
                if (line.prefix() != text) line.prefix(text)
            }
        }

        private fun line(
            index: Int,
            of: Int,
        ): Team {
            // A colour code alone shows nothing, and each line needs a name of its own.
            val name = "§${index.toString(HEX)}"
            objective.getScore(name).score = of - index
            return board.registerNewTeam("line-$index").apply { addEntry(name) }
        }
    }

    private companion object {
        /** Minecraft shows no more. */
        const val MOST = 15
        const val HEX = 16
    }
}
