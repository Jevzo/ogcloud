package io.ogwars.cloud.node.core.command

import io.ogwars.cloud.contracts.node.v1.AdminRequest
import io.ogwars.cloud.node.client.NodeSession
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.text.reason
import io.ogwars.cloud.text.RichText
import java.util.concurrent.CompletableFuture

/** What subcommands that ask the gateway share: they answer in the catalog's words, failures included. */
internal abstract class GatewayCommands(
    protected val messages: Messages,
    protected val session: NodeSession,
) {
    private val log = System.getLogger(javaClass.name)

    /** Asks for an admin's change under their name (D-0132); a refusal tells them why. */
    protected fun admin(
        call: Invocation,
        request: AdminRequest.Builder,
        done: () -> Unit,
    ) = answer(call, session.adminRequest(request.setActingPlayerUuid(call.player.toString()))) {
        if (it.error.isEmpty()) done() else failed(call, messages.reason(it.error))
    }

    /** Runs [then] with the answer; a failed query tells the sender instead. */
    protected fun <T> answer(
        call: Invocation,
        future: CompletableFuture<T>,
        then: (T) -> Unit,
    ) {
        future.whenComplete { value, error ->
            val failure = error ?: runCatching { then(value) }.exceptionOrNull()
            if (failure != null) {
                log.log(System.Logger.Level.WARNING, "An /ogcloud command failed", failure)
                failed(call, messages.text(Message.ERROR_UNAVAILABLE))
            }
        }
    }

    protected fun failed(
        call: Invocation,
        error: RichText,
    ) = reply(call, Message.FAILED, "error" to error)

    protected fun reply(
        call: Invocation,
        message: Message,
        vararg values: Pair<String, Any?>,
    ) = call.sender.say(messages, message, *values)
}
