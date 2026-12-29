package io.ogwars.cloud.node.core.text

import io.ogwars.cloud.text.RichText

/** A part of a line that does something when it is clicked: it runs [command], or only puts it into the chat box. */
data class ChatAction(
    val text: RichText,
    val command: String,
    val runs: Boolean = true,
)

/** The line as it reads where nothing can be clicked. */
fun RichText.followedBy(actions: List<ChatAction>): RichText = actions.fold(this) { line, action -> line + action.text }
