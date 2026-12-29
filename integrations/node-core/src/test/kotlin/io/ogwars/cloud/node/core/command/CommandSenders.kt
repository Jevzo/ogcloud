package io.ogwars.cloud.node.core.command

import io.ogwars.cloud.contracts.PermissionNodes
import io.ogwars.cloud.node.core.text.ChatAction
import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.text.toPlain
import java.util.UUID

/** What each reply starts with, which the tests leave out. */
const val PREFIX = "| OgCloud > "

/** Somebody who runs commands and records what they read, and what they could click with the command behind it. */
class RecordingSender(
    private vararg val nodes: String,
    override val player: UUID? = UUID.randomUUID(),
) : CommandSender {
    val replies = mutableListOf<String>()
    val offers = mutableListOf<ChatAction>()

    /** The clickable words with their commands; one that only fills the chat box ends in dots. */
    val clicks: List<Pair<String, String>> get() = offers.map(::read)

    override fun hasPermission(node: String) = PermissionNodes.WILDCARD in nodes || node in nodes

    override fun reply(text: RichText) {
        replies += text.toPlain().removePrefix(PREFIX)
    }

    override fun reply(
        text: RichText,
        actions: List<ChatAction>,
    ) {
        reply(text)
        offers += actions
    }

    override fun offer(action: ChatAction) {
        offers += action
    }
}

fun read(action: ChatAction): Pair<String, String> =
    action.text
        .toPlain()
        .removePrefix(PREFIX)
        .trim() to action.command + if (action.runs) "" else "..."
