package io.ogwars.cloud.examples.proxy.stats

import io.ogwars.cloud.examples.api.Mode
import io.ogwars.cloud.examples.api.Period
import io.ogwars.cloud.examples.core.Reason
import io.ogwars.cloud.examples.core.Refusal
import io.ogwars.cloud.examples.proxy.Hub
import io.ogwars.cloud.examples.proxy.playerOf
import com.velocitypowered.api.command.SimpleCommand
import com.velocitypowered.api.proxy.Player
import java.util.concurrent.CompletableFuture

/** What `/stats` and `/top` share: the mode comes first, and without one a player gets to choose. */
internal abstract class ModeCommand(
    protected val hub: Hub,
    private val name: String,
) : SimpleCommand {
    protected abstract fun show(
        player: Player,
        mode: Mode,
        rest: List<String>,
    ): CompletableFuture<*>

    override fun execute(invocation: SimpleCommand.Invocation) {
        val player = hub.playerOf(invocation.source()) ?: return
        val arguments = invocation.arguments().toList()
        val answer =
            hub.database.run(hub.scores::modes).thenCompose { modes ->
                val asked = arguments.firstOrNull()
                val mode =
                    if (asked ==
                        null
                    ) {
                        modes.singleOrNull()
                    } else {
                        modes.find { it.id.equals(asked, ignoreCase = true) }
                    }
                if (mode != null) return@thenCompose show(player, mode, arguments.drop(1))
                if (asked != null) throw Refusal(Reason.UNKNOWN_MODE)
                choose(player, modes)
                CompletableFuture.completedFuture(null)
            }
        hub.answer(player, answer)
    }

    override fun suggestAsync(invocation: SimpleCommand.Invocation): CompletableFuture<List<String>> {
        val typed = invocation.arguments().singleOrNull().orEmpty()
        if (invocation.arguments().size > 1) return CompletableFuture.completedFuture(emptyList())
        return hub.database.run(hub.scores::modes).handle { modes, _ ->
            modes.orEmpty().map(Mode::id).filter { it.startsWith(typed, ignoreCase = true) }
        }
    }

    private fun choose(
        player: Player,
        modes: List<Mode>,
    ) {
        if (modes.isEmpty()) {
            player.sendMessage(hub.texts.line("stats.none"))
            return
        }
        player.sendMessage(hub.texts.line("stats.choose"))
        modes.forEach {
            val show = hub.texts.button("stats.button.show", "/$name ${it.id}")
            player.sendMessage(hub.texts.of("stats.mode", "mode" to it.title, "show" to show))
        }
    }
}

/** `/stats [mode] [player]` */
internal class StatsCommand(
    hub: Hub,
) : ModeCommand(hub, "stats") {
    override fun show(
        player: Player,
        mode: Mode,
        rest: List<String>,
    ): CompletableFuture<*> =
        hub.database
            .run { connection ->
                val about =
                    rest.firstOrNull()?.let { hub.players.named(connection, it) }
                        ?: hub.players.known(connection, player.uniqueId)
                val periods = Period.entries.associateWith { hub.scores.of(connection, about.id, mode.id, it) }
                about to periods
            }.thenCompose { (about, periods) ->
                hub.names.of(about).thenAccept { name ->
                    player.sendMessage(hub.texts.line("stats.of", "player" to name, "mode" to mode.title))
                    mode.stats.forEach { (stat, title) ->
                        player.sendMessage(
                            hub.texts.of(
                                "stats.row",
                                "stat" to title,
                                "total" to (periods.getValue(Period.ALL_TIME)[stat] ?: 0),
                                "month" to (periods.getValue(Period.THIS_MONTH)[stat] ?: 0),
                            ),
                        )
                    }
                }
            }
}

/** `/top [mode] [month]` */
internal class TopCommand(
    hub: Hub,
) : ModeCommand(hub, "top") {
    override fun show(
        player: Player,
        mode: Mode,
        rest: List<String>,
    ): CompletableFuture<*> {
        val month = rest.firstOrNull().equals("month", ignoreCase = true)
        val period = if (month) Period.THIS_MONTH else Period.ALL_TIME
        return hub.database.run { hub.scores.top(it, mode.id, period, PLACES) }.thenAccept { top ->
            val title = if (month) "top.month" else "top"
            player.sendMessage(
                hub.texts.line(title, "mode" to mode.title, "stat" to mode.stats.getValue(mode.rankedBy)),
            )
            if (top.isEmpty()) player.sendMessage(hub.texts.of("top.empty"))
            top.forEach {
                player.sendMessage(
                    hub.texts.of("top.row", "place" to it.place, "player" to it.name, "value" to it.value),
                )
            }
        }
    }

    private companion object {
        const val PLACES = 10
    }
}
