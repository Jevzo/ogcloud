package io.ogwars.cloud.examples.lobby.look

import io.ogwars.cloud.examples.api.Mode
import io.ogwars.cloud.examples.api.Period
import io.ogwars.cloud.examples.api.Standing
import io.ogwars.cloud.examples.lobby.Config
import io.ogwars.cloud.examples.lobby.Lobby
import io.ogwars.cloud.examples.lobby.grouped
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.JoinConfiguration
import org.bukkit.World
import org.bukkit.entity.Display
import org.bukkit.entity.TextDisplay
import java.util.concurrent.CompletableFuture

/** Leaderboards that hang in the air, each of one game mode. */
internal class Boards(
    private val lobby: Lobby,
    config: Map<String, Config>,
    world: World,
) {
    private val boards =
        config.values.map {
            val at = it.place("at", world)
            // Otherwise the board goes with its chunk as soon as nobody is near.
            world.addPluginChunkTicket(at.blockX shr CHUNK, at.blockZ shr CHUNK, lobby.plugin)
            val display =
                world.spawn(at, TextDisplay::class.java) { text ->
                    text.isPersistent = false
                    // On a wall it looks the way the config says; in the open it turns to whoever reads it.
                    val isOnWall = it.part("at").has("yaw")
                    text.billboard = if (isOnWall) Display.Billboard.FIXED else Display.Billboard.VERTICAL
                    text.lineWidth = WIDE
                }
            Board(
                it.text("mode"),
                it.text("title"),
                it.one("period", Period.values()),
                it.number("places", 1..MOST, PLACES),
                display,
            )
        }

    /** Once a minute. */
    fun refresh() {
        if (boards.isEmpty()) return
        lobby.network.stats.modes().whenComplete { modes, error ->
            if (error == null) boards.forEach { board -> refresh(board, modes.find { it.id == board.mode }) }
        }
    }

    private fun refresh(
        board: Board,
        mode: Mode?,
    ) {
        val best =
            if (mode == null) {
                CompletableFuture.completedFuture(emptyList())
            } else {
                lobby.network.stats.top(mode.id, board.period, board.places)
            }
        best.whenComplete { standings, error ->
            if (error == null) lobby.onServer { board.display.text(text(board, mode, standings)) }
        }
    }

    private fun text(
        board: Board,
        mode: Mode?,
        standings: List<Standing>,
    ): Component {
        if (mode == null) return lines(lobby.texts.lines("board.soon", "mode" to board.title))
        val head =
            lobby.texts.lines(
                if (board.period == Period.ALL_TIME) "board.all-time" else "board.month",
                "mode" to mode.title,
                "stat" to mode.stats.getValue(mode.rankedBy),
            )
        val rows =
            standings.map {
                lobby.texts.of("board.row", "place" to it.place, "player" to it.name, "value" to it.value.grouped())
            }
        return lines(head + rows.ifEmpty { listOf(lobby.texts.of("board.empty")) })
    }

    private fun lines(all: List<Component>) = Component.join(JoinConfiguration.newlines(), all)

    private class Board(
        val mode: String,
        /** For as long as no server has told what the mode is called. */
        val title: String,
        val period: Period,
        val places: Int,
        val display: TextDisplay,
    )

    private companion object {
        const val CHUNK = 4
        const val WIDE = 400
        const val MOST = 50
        const val PLACES = 10
    }
}
