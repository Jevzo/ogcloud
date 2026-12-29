package io.ogwars.cloud.velocity

import io.ogwars.cloud.node.core.command.CommandSender
import io.ogwars.cloud.node.core.text.ChatAction
import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.text.toComponent
import com.velocitypowered.api.command.CommandSource
import com.velocitypowered.api.proxy.Player
import java.util.UUID

/** Whoever runs one of OgCloud's commands on Velocity. */
internal class VelocitySender(
    private val source: CommandSource,
) : CommandSender {
    override val player: UUID? = (source as? Player)?.uniqueId

    override fun hasPermission(node: String) = source.hasPermission(node)

    override fun reply(text: RichText) = source.sendMessage(text.toComponent())

    override fun reply(
        text: RichText,
        actions: List<ChatAction>,
    ) = source.sendMessage(text.toComponent(actions))
}
