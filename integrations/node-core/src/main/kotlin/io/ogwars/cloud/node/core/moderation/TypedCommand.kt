package io.ogwars.cloud.node.core.moderation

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
}
