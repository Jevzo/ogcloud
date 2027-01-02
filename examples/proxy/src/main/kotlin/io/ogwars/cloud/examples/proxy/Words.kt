package io.ogwars.cloud.examples.proxy

import com.velocitypowered.api.command.CommandSource
import com.velocitypowered.api.command.RawCommand
import com.velocitypowered.api.command.SimpleCommand
import com.velocitypowered.api.proxy.Player
import java.util.concurrent.CompletableFuture

/** What tab offers behind a word. */
internal typealias Offers = (Player) -> CompletableFuture<List<String>>

/** One thing a command does, such as `add` in `/friend add <player>`; [needs] names what has to follow it. */
internal class Word(
    val name: String,
    val needs: String? = null,
    val permission: String? = null,
    val offers: Offers = { CompletableFuture.completedFuture(emptyList()) },
    val run: (Player, List<String>) -> CompletableFuture<*>,
)

/** A command for players that is made of [words]; without one that it knows, it lists those the player may use. */
internal class WordCommand(
    private val hub: Hub,
    private val name: String,
    private val words: List<Word>,
) : SimpleCommand {
    override fun execute(invocation: SimpleCommand.Invocation) {
        val player = hub.playerOf(invocation.source()) ?: return
        run(player, invocation.arguments().toList())
    }

    fun run(
        player: Player,
        arguments: List<String>,
    ) {
        val word = allowed(player).find { it.name.equals(arguments.firstOrNull(), ignoreCase = true) }
        val rest = arguments.drop(1)
        when {
            word == null -> help(player)
            word.needs != null && rest.isEmpty() -> player.sendMessage(usage(word))
            else -> hub.answer(player, word.run(player, rest))
        }
    }

    override fun suggestAsync(invocation: SimpleCommand.Invocation): CompletableFuture<List<String>> {
        val player = invocation.source() as? Player ?: return CompletableFuture.completedFuture(emptyList())
        val arguments = invocation.arguments()
        val typed = arguments.lastOrNull().orEmpty()
        val offers =
            when {
                arguments.size <= 1 -> CompletableFuture.completedFuture(allowed(player).map(Word::name))
                arguments.size == 2 -> allowed(player).find { it.name == arguments[0] }?.offers?.invoke(player)
                else -> null
            } ?: CompletableFuture.completedFuture(emptyList())
        // Without the database there is nothing to offer, which is no reason to complain at every key.
        return offers.handle { found, _ -> found.orEmpty().filter { it.startsWith(typed, ignoreCase = true) } }
    }

    private fun allowed(player: Player) = words.filter { it.permission == null || player.hasPermission(it.permission) }

    private fun help(player: Player) {
        player.sendMessage(hub.texts.line("$name.help"))
        allowed(player).forEach { player.sendMessage(usage(it)) }
    }

    private fun usage(word: Word) =
        hub.texts.of(
            "help",
            "command" to listOfNotNull("/$name", word.name, word.needs).joinToString(" "),
            "what" to hub.texts.of("$name.help.${word.name}"),
        )
}

/** A command that takes everything behind it as one text, such as a chat. */
internal class TextCommand(
    private val hub: Hub,
    private val run: (Player, String) -> CompletableFuture<*>,
) : RawCommand {
    override fun execute(invocation: RawCommand.Invocation) {
        val player = hub.playerOf(invocation.source()) ?: return
        hub.answer(player, run(player, invocation.arguments().trim()))
    }
}

internal fun Hub.playerOf(source: CommandSource): Player? {
    if (source is Player) return source
    source.sendMessage(texts.line("players-only"))
    return null
}

internal fun done(): CompletableFuture<Unit> = CompletableFuture.completedFuture(Unit)
