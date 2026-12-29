package io.ogwars.cloud.node.core.command

import io.ogwars.cloud.contracts.events.v1.RoutingStrategy
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.text.Messages

/** What of `/ogcloud` belongs to the backends, whose worlds it edits; the proxy passes these on instead of answering. */
enum class BackendCommand(
    val word: String,
) {
    NPC("npc"),
    PORTAL("portal"),
}

/**
 * The frame of the subcommands under one [root], such as `/ogcloud npc`, that edit things of the group: the API applies
 * the changes, which the gateway checks and passes on (D-0129, D-0361).
 */
class EditCommands(
    private val root: BackendCommand,
    private val permission: String,
    private val messages: Messages,
    /** What the player reads once a change is on its way. */
    private val sent: Message,
) {
    fun read(
        name: String,
        vararg arguments: Argument,
        run: (Invocation) -> Unit,
    ) = Subcommand(listOf(root.word, name), arguments.asList(), permission, run = run)

    /** One that needs a player: the gateway asks who acts. */
    fun change(
        name: String,
        vararg arguments: Argument,
        run: (Invocation) -> Unit,
    ) = Subcommand(listOf(root.word, name), arguments.asList(), permission, playersOnly = true, run = run)

    /** Tells the player whether their change got out. */
    fun answer(
        call: Invocation,
        sent: Boolean,
    ) {
        if (sent) {
            call.sender.say(messages, this.sent)
        } else {
            call.sender.say(messages, Message.FAILED, "error" to messages.text(Message.ERROR_NOT_CONNECTED))
        }
    }

    /**
     * Calls [then] with the strategy the player typed as [STRATEGY], or with the unset one, which leaves the choice to the
     * network; one that does not exist is refused.
     */
    fun withStrategy(
        call: Invocation,
        then: (RoutingStrategy) -> Unit,
    ) {
        val typed = call.optional(STRATEGY) ?: return then(RoutingStrategy.ROUTING_STRATEGY_UNSPECIFIED)
        val strategy =
            routingStrategy(typed)
                ?: return call.sender.say(messages, Message.STRATEGY_INVALID, STRATEGY to typed)
        then(strategy)
    }

    companion object {
        /** The name of the argument [withStrategy] reads. */
        const val STRATEGY = "strategy"

        val strategyArgument =
            Argument(STRATEGY, optional = true, suggestions = {
                RoutingStrategy.entries
                    .filter { it != RoutingStrategy.ROUTING_STRATEGY_UNSPECIFIED && it != RoutingStrategy.UNRECOGNIZED }
                    .map { it.typed() }
            })
    }
}
