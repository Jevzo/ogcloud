package io.ogwars.cloud.node.core.command

import io.ogwars.cloud.contracts.PlayerNames
import io.ogwars.cloud.contracts.node.v1.AdminRequest
import io.ogwars.cloud.contracts.node.v1.PlayerReport
import io.ogwars.cloud.node.client.NodeSession
import io.ogwars.cloud.node.core.moderation.ChatWatch
import io.ogwars.cloud.node.core.runtime.OnlinePlayer
import io.ogwars.cloud.node.core.state.NetworkState
import io.ogwars.cloud.node.core.text.ChatAction
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.text.Messages
import java.util.UUID

/**
 * `/report <player>` for everybody, for one of the reasons the owner configured (D-0363). The API decides, whose answer
 * comes back as an outcome.
 */
class ReportCommand(
    messages: Messages,
    session: NodeSession,
    private val network: NetworkState,
    private val chat: ChatWatch,
    private val onlinePlayers: (UUID?) -> List<OnlinePlayer>,
) : GatewayCommands(messages, session) {
    private val reasons: List<String> get() = network.settings.reportReasonsList

    /** Without a reason there is nothing to report for, and `/report` is left to the servers' plugins. */
    val isOffered: Boolean get() = reasons.isNotEmpty()

    fun execute(
        sender: CommandSender,
        words: List<String>,
    ) {
        val call = Invocation(sender, emptyMap())
        val player = words.firstOrNull().orEmpty()
        val typed = words.drop(1).joinToString(" ")
        val reason = reasons.firstOrNull { it.equals(typed, ignoreCase = true) }
        when {
            sender.player == null -> sender.reply(messages.text(Message.PLAYERS_ONLY))
            player.isEmpty() -> reply(call, Message.REPORT_USAGE)
            !player.matches(NAME) -> reply(call, Message.PLAYER_UNKNOWN, "player" to player)
            reason == null -> choose(call, player)
            else -> report(call, player, reason)
        }
    }

    private fun choose(
        call: Invocation,
        player: String,
    ) {
        reply(call, Message.REPORT_REASONS, "player" to player)
        reasons.forEach { reason ->
            val line = messages.prefixed(Message.REPORT_REASON, "reason" to reason)
            call.sender.offer(ChatAction(line, "/report $player $reason"))
        }
    }

    private fun report(
        call: Invocation,
        player: String,
        reason: String,
    ) {
        // Whatever made them report was written just now.
        chat.flush()
        val report = PlayerReport.newBuilder().setPlayerName(player).setReason(reason)
        admin(call, AdminRequest.newBuilder().setReport(report)) {
            reply(call, Message.REPORT_SENT, "player" to player)
        }
    }

    /** What may follow what is typed: whom to report, then why. */
    fun complete(
        sender: CommandSender,
        words: List<String>,
    ): List<String> {
        val choices =
            if (words.size <= 1) {
                onlinePlayers(sender.player).map { it.name }
            } else {
                reasons.mapNotNull { restOf(it, words.subList(1, words.lastIndex)) }
            }
        return choices.filter { it.startsWith(words.lastOrNull().orEmpty(), ignoreCase = true) }.distinct().sorted()
    }

    private companion object {
        val NAME = Regex(PlayerNames.PATTERN)
    }
}
