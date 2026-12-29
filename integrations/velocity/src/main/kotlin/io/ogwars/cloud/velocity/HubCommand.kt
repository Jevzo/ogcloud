package io.ogwars.cloud.velocity

import io.ogwars.cloud.node.core.runtime.ProxyRuntime
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.text.toComponent
import com.velocitypowered.api.command.SimpleCommand
import com.velocitypowered.api.proxy.Player

/** `/hub`, `/leave` and `/l`, for every player (D-0362). */
internal class HubCommand(
    private val runtime: ProxyRuntime,
    private val messages: Messages,
) : SimpleCommand {
    override fun execute(invocation: SimpleCommand.Invocation) {
        val source = invocation.source()
        if (source is Player) {
            runtime.toDefaultGroup(source.uniqueId)
        } else {
            source.sendMessage(messages.text(Message.PLAYERS_ONLY).toComponent())
        }
    }
}
