package io.ogwars.cloud.node.core.moderation

import io.ogwars.cloud.contracts.PlayerNames
import io.ogwars.cloud.contracts.events.v1.SaidLine
import io.ogwars.cloud.contracts.node.v1.ChatLine
import io.ogwars.cloud.contracts.node.v1.ChatLines
import io.ogwars.cloud.contracts.toInstant
import io.ogwars.cloud.contracts.toTimestamp
import io.ogwars.cloud.node.core.runtime.OnlinePlayer
import io.ogwars.cloud.node.core.state.NetworkState
import java.time.Clock
import java.time.Duration

/**
 * What this proxy's players write, passed on once a second for the reports of the next minutes (D-0365). It is read on
 * the proxy, which sees it the same way for every kind of server. Nothing is read while nobody can be reported, and
 * nothing of a muted player, since nobody gets to see that. Safe on any thread.
 */
class ChatWatch(
    private val mutes: MuteGuard,
    private val network: NetworkState,
    private val clock: Clock,
    /** False when nobody takes it right now, as without a session. */
    private val send: (ChatLines) -> Boolean,
) {
    private val waiting = ArrayDeque<ChatLine>()

    fun said(
        player: OnlinePlayer,
        text: String,
    ) {
        if (mutes.refusal(player.uuid) == null) add(player, text)
    }

    /** A command with or without its slash; only those for talking are read. */
    fun ran(
        player: OnlinePlayer,
        command: String,
    ) {
        if (mutes.refusal(player.uuid, command) != null) return
        val typed = TypedCommand(command)
        when (typed.name) {
            in PRIVATE -> {
                val recipient = typed.arguments.substringBefore(' ')
                if (!recipient.matches(NAME)) return
                add(player, typed.arguments.substringAfter(' ', "")) { setRecipientName(recipient) }
            }

            in ANSWERS -> {
                add(player, typed.arguments) { setReply(true) }
            }

            in PUBLIC -> {
                if (typed.arguments.isNotEmpty()) add(player, "/${typed.name} ${typed.arguments}")
            }
        }
    }

    private fun add(
        player: OnlinePlayer,
        text: String,
        addressed: SaidLine.Builder.() -> Unit = {},
    ) {
        val server = player.serverId
        val shown = text.trim().take(LONGEST)
        if (server == null || shown.isEmpty() || network.settings.reportReasonsList.isEmpty()) return
        val said =
            SaidLine
                .newBuilder()
                .setPlayerUuid(player.uuid.toString())
                .setPlayerName(player.name)
                .setText(shown)
                .setSaidAt(clock.instant().toTimestamp())
                .apply(addressed)
        val line =
            ChatLine
                .newBuilder()
                .setServerId(server)
                .setSaid(said)
                .build()
        synchronized(waiting) {
            waiting += line
            if (waiting.size >= MOST_WAITING) flush()
            if (waiting.size >= MOST_WAITING) waiting.removeFirst()
        }
    }

    /**
     * Passes on what was written since the last time; a report asks for it first, so the last line is in it. What nobody
     * takes waits for the next time, but not for long: the platform holds a time that far back for a wrong clock.
     */
    fun flush() {
        synchronized(waiting) {
            val oldest = clock.instant().minus(LONGEST_WAIT)
            waiting.removeAll { it.said.saidAt.toInstant() < oldest }
            if (waiting.isEmpty()) return
            if (send(ChatLines.newBuilder().addAllLines(waiting).build())) waiting.clear()
        }
    }

    private companion object {
        val NAME = Regex(PlayerNames.PATTERN)

        /** Minecraft's own commands and the usual ones of plugins, by whom they name first. */
        val PRIVATE = setOf("msg", "tell", "w", "whisper", "pm", "dm", "m")
        val ANSWERS = setOf("r", "reply")
        val PUBLIC = setOf("me", "teammsg", "tm")

        /** What Minecraft lets a player write at once. */
        const val LONGEST = 256

        /** Stays well below the size of one message, however long the lines are. */
        const val MOST_WAITING = 500
        val LONGEST_WAIT: Duration = Duration.ofMinutes(1)
    }
}
