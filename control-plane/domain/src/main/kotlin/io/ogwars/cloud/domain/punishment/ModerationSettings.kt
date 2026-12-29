package io.ogwars.cloud.domain.punishment

import io.ogwars.cloud.domain.text.FieldText
import io.ogwars.cloud.domain.text.requireTexts
import io.ogwars.cloud.text.TextField

/** How punished players are told, what a muted one cannot do beside writing (D-0364), and what players can report. */
data class ModerationSettings(
    /** For punishments whose template has no text of its own, in the tag format (D-0200). */
    val muteMessage: String,
    val kickMessage: String,
    val banMessage: String,
    /** Stands for the end of a punishment that never ends. */
    val permanentText: String,
    /** Commands without their slash, beside those every server has for talking. */
    val mutedCommands: List<String>,
    /** In the order players read them; none switches reporting off (D-0363). */
    val reportReasons: List<String>,
) {
    /** Refuses texts their fields may not hold and commands no player could type, before a save. */
    fun requireValid() {
        val texts =
            listOf(
                FieldText("muteMessage", TextField.MUTE_MESSAGE, muteMessage),
                FieldText("kickMessage", TextField.PUNISHMENT_KICK_MESSAGE, kickMessage),
                FieldText("banMessage", TextField.BAN_MESSAGE, banMessage),
                FieldText("permanentText", TextField.PERMANENT_TEXT, permanentText),
            )
        texts.forEach { require(it.source.isNotBlank()) { "${it.label} must not be blank" } }
        requireTexts(*texts.toTypedArray())
        require(mutedCommands.size <= MAX_COMMANDS) { "At most $MAX_COMMANDS commands" }
        mutedCommands.forEach {
            require(COMMAND.matches(it)) { "'$it' is no command: write it in lowercase, without its slash" }
        }
        require(reportReasons.size <= MAX_REPORT_REASONS) { "At most $MAX_REPORT_REASONS reasons" }
        reportReasons.forEach {
            requireReason(it, MAX_REPORT_REASON)
            require(it == it.trim()) { "The reason '$it' starts or ends with a space" }
        }
        require(reportReasons.distinctBy(String::lowercase).size == reportReasons.size) {
            "A reason stands there twice"
        }
    }

    companion object {
        /** The rule for a command's name, also published in the API contract. */
        const val COMMAND_PATTERN = "^[a-z0-9_.:-]{1,64}$"
        private val COMMAND = Regex(COMMAND_PATTERN)
        private const val MAX_COMMANDS = 200

        /** As many as players find their way through in the chat. */
        const val MAX_REPORT_REASONS = 30

        /** Fits a line of chat with the command before it, which holds 100 characters up to Minecraft 1.10. */
        const val MAX_REPORT_REASON = 70
    }
}
