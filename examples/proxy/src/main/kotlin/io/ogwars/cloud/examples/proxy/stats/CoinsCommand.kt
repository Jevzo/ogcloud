package io.ogwars.cloud.examples.proxy.stats

import io.ogwars.cloud.examples.api.Person
import io.ogwars.cloud.examples.core.Reason
import io.ogwars.cloud.examples.core.Refusal
import io.ogwars.cloud.examples.proxy.Hub
import io.ogwars.cloud.examples.proxy.playerOf
import com.velocitypowered.api.command.CommandSource
import com.velocitypowered.api.command.SimpleCommand
import com.velocitypowered.api.proxy.Player
import java.sql.Connection
import java.util.concurrent.CompletableFuture

/** `/coins`: one's own, and for admins and the console those of everybody. */
internal class CoinsCommand(
    private val hub: Hub,
) : SimpleCommand {
    override fun execute(invocation: SimpleCommand.Invocation) {
        val source = invocation.source()
        val arguments = invocation.arguments()
        if (arguments.isEmpty() || !source.hasPermission(ADMIN)) {
            hub.playerOf(source)?.let { hub.answer(it, own(it)) }
            return
        }
        val name = arguments.getOrNull(1)
        val amount = arguments.getOrNull(2)?.toLongOrNull()?.takeIf { it >= 0 }
        val change =
            when {
                arguments.size == 1 -> show(source, arguments[0])
                name == null || amount == null -> null
                arguments[0] == "set" -> change(source, name) { hub.purse.set(it, id, amount) }
                amount == 0L -> null
                arguments[0] == "add" -> change(source, name) { hub.purse.give(it, id, amount) }
                arguments[0] == "remove" -> change(source, name) { take(it, this, amount) }
                else -> null
            }
        if (change == null) source.sendMessage(hub.texts.line("coins.usage")) else hub.answer(source, change)
    }

    override fun suggest(invocation: SimpleCommand.Invocation): List<String> =
        if (invocation.arguments().size > 1 || !invocation.source().hasPermission(ADMIN)) {
            emptyList()
        } else {
            CHANGES.filter { it.startsWith(invocation.arguments().firstOrNull().orEmpty()) }
        }

    private fun own(player: Player): CompletableFuture<*> =
        hub.database.run { hub.purse.balance(it, player.uniqueId) }.thenAccept {
            player.sendMessage(hub.texts.line("coins", "coins" to it))
        }

    private fun show(
        source: CommandSource,
        name: String,
    ): CompletableFuture<*> = change(source, name) {}

    private fun take(
        connection: Connection,
        player: Person,
        amount: Long,
    ) {
        if (!hub.purse.take(connection, player.id, amount)) throw Refusal(Reason.NOT_ENOUGH_COINS)
    }

    private fun change(
        source: CommandSource,
        name: String,
        change: Person.(Connection) -> Unit,
    ): CompletableFuture<*> =
        hub.database
            .run { connection ->
                val player = hub.players.named(connection, name)
                player.change(connection)
                player to hub.purse.balance(connection, player.id)
            }.thenCompose { (player, coins) ->
                hub.names.of(player).thenAccept {
                    source.sendMessage(hub.texts.line("coins.of", "player" to it, "coins" to coins))
                }
            }

    companion object {
        const val ADMIN = "network.coins.admin"
        private val CHANGES = listOf("add", "remove", "set")
    }
}
