package io.ogwars.cloud.node.core.moderation

import io.ogwars.cloud.node.core.state.NetworkState
import java.util.Locale

/** A command as a player typed it, with or without its slash. */
internal class TypedCommand(
    line: String,
) {
    private val words = line.removePrefix("/").trimStart()

    /** In small letters, with the namespace if somebody typed it. */
    val typed: String = words.substringBefore(' ').lowercase(Locale.ROOT)

    /** Without the namespace: every command also goes by its full name, as `/minecraft:msg` does. */
    val name: String = typed.substringAfterLast(':')

    val arguments: String = words.substringAfter(' ', "").trim()

    /** What it says to others; null for a command that is not for talking. */
    val spoken: Spoken? =
        when (name) {
            in PRIVATE -> Spoken.To(arguments.substringBefore(' '), arguments.substringAfter(' ', "").trim())
            in ANSWERS -> Spoken.Answer(arguments)
            in PUBLIC -> Spoken.Aloud(arguments)
            else -> null
        }

    /** Whether it is one with which Minecraft itself, 1.8 included, lets players whisper. */
    val isMinecraftsWhisper: Boolean = name in WHISPERS

    /** Whether it is any of Minecraft's own for talking. */
    val isMinecrafts: Boolean = isMinecraftsWhisper || name in PUBLIC

    /** Whether the owner named it among the network's commands for talking. */
    fun isListedIn(network: NetworkState): Boolean {
        val listed = network.settings.punishments.mutedCommandsList
        return name in listed || typed in listed
    }

    private companion object {
        val WHISPERS = setOf("msg", "tell", "w")

        /** With the usual ones of plugins, which a mute leaves to the owner's list: `/m` may as well open a menu. */
        val PRIVATE = WHISPERS + setOf("whisper", "pm", "dm", "m")
        val ANSWERS = setOf("r", "reply")
        val PUBLIC = setOf("me", "teammsg", "tm")
    }
}

internal sealed interface Spoken {
    val text: String

    data class To(
        val recipient: String,
        override val text: String,
    ) : Spoken

    /** To whoever wrote to them last. */
    data class Answer(
        override val text: String,
    ) : Spoken

    data class Aloud(
        override val text: String,
    ) : Spoken
}
