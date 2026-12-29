package io.ogwars.cloud.node.core.command

import io.ogwars.cloud.contracts.PermissionNodes
import io.ogwars.cloud.contracts.events.v1.AdminOutcome
import io.ogwars.cloud.contracts.events.v1.CaseChanged
import io.ogwars.cloud.contracts.events.v1.CaseInfo
import io.ogwars.cloud.contracts.events.v1.CaseOutcome
import io.ogwars.cloud.contracts.events.v1.CaseState
import io.ogwars.cloud.contracts.node.v1.AdminRequest
import io.ogwars.cloud.contracts.node.v1.CaseCommand
import io.ogwars.cloud.contracts.node.v1.ReportNotices
import io.ogwars.cloud.node.client.NodeSession
import io.ogwars.cloud.node.core.query.NodeQueries
import io.ogwars.cloud.node.core.runtime.OnlinePlayer
import io.ogwars.cloud.node.core.text.ChatAction
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.text.RichText
import java.util.UUID

/** A line for one player, with what they can click in it. */
data class ChatNote(
    val text: RichText,
    val actions: List<ChatAction> = emptyList(),
)

/** `/ogcloud reports` and what moderators read about cases (D-0363). The API decides, and says what became of it. */
internal class CaseCommands(
    messages: Messages,
    private val queries: NodeQueries,
    session: NodeSession,
    private val onlinePlayers: () -> List<OnlinePlayer>,
    private val hasPermission: (UUID, String) -> Boolean,
) : GatewayCommands(messages, session) {
    private val number = Argument("case")

    val subcommands =
        listOf(
            subcommand(null) { list(it) },
            subcommand("take", number) { call -> change(call) { setTake(true) } },
            subcommand("release", number) { call -> change(call) { setRelease(true) } },
            subcommand(
                "assign",
                number,
                Argument("moderator", suggestions = { onlinePlayers().map { it.name } }),
            ) { call -> change(call) { setAssignTo(call.word("moderator")) } },
            subcommand(CLOSE, number, Argument(OUTCOMES, suggestions = { Outcome.entries.map { it.typed } })) {
                close(it)
            },
            subcommand("notify", Argument("shown", Argument.Kind.BOOLEAN)) { notices(it) },
        )

    private fun subcommand(
        word: String?,
        vararg arguments: Argument,
        run: (Invocation) -> Unit,
    ) = Subcommand(
        listOfNotNull(REPORTS, word),
        arguments.toList(),
        PermissionNodes.MOD_REPORTS,
        playersOnly = true,
        run = run,
    )

    private fun list(call: Invocation) =
        answer(call, queries.cases(call.player)) { found ->
            if (found.casesCount == 0) {
                reply(call, Message.CASES_EMPTY)
                return@answer
            }
            reply(call, Message.CASES_HEADER, "count" to found.casesCount + found.more)
            found.casesList.forEach { call.sender.reply(line(it), actions(it, call.player)) }
            if (found.more > 0) reply(call, Message.CASES_MORE, "count" to found.more)
        }

    private fun line(case: CaseInfo): RichText {
        val said =
            messages.prefixed(
                Message.CASES_ENTRY,
                "id" to case.number,
                "player" to case.playerName,
                "reasons" to case.reasonsList.joinToString(", "),
            )
        return said + counted(case.reports) + heldBy(case.moderator)
    }

    /** Why somebody was reported and what became of it, for their history. */
    fun history(
        case: CaseInfo,
        date: String,
    ): RichText {
        val state =
            when (case.state) {
                CaseState.CASE_STATE_CLOSED -> messages.text(Message.CASE_ENDED, "outcome" to outcome(case))
                CaseState.CASE_STATE_TAKEN -> heldBy(case.moderator)
                else -> messages.text(Message.CASE_WAITS)
            }
        val reasons = case.reasonsList.joinToString(", ")
        val said =
            messages.prefixed(Message.HISTORY_CASE, "id" to case.number, "date" to date, "reasons" to reasons)
        return said + counted(case.reports) + state
    }

    private fun outcome(case: CaseInfo): RichText? =
        Outcome.entries.firstOrNull { it.proto == case.outcome }?.let { messages.text(it.text) }

    private fun counted(reports: Int) =
        if (reports > 1) messages.text(Message.CASE_REPORTS, "count" to reports) else RichText.plain("")

    private fun heldBy(moderator: String) =
        if (moderator.isEmpty()) RichText.plain("") else messages.text(Message.CASE_HELD, "moderator" to moderator)

    private fun change(
        call: Invocation,
        command: CaseCommand.Builder.() -> Unit,
    ) {
        // Written as people write it: 12 or #12.
        val number = call.word("case").removePrefix("#").toLongOrNull()
        if (number == null || number <= 0) {
            reply(call, Message.CASE_INVALID, "case" to call.word("case"))
            return
        }
        val request =
            AdminRequest.newBuilder().setCaseCommand(
                CaseCommand.newBuilder().setNumber(number).apply(command),
            )
        admin(call, request) { reply(call, Message.CASE_SENT, "id" to number) }
    }

    private fun close(call: Invocation) {
        val outcome = Outcome.entries.firstOrNull { it.typed.equals(call.word(OUTCOMES), ignoreCase = true) }
        if (outcome == null) {
            reply(call, Message.USAGE, "usage" to "$REPORTS $CLOSE ${call.word("case")} $OUTCOMES")
        } else {
            change(call) { setClose(outcome.proto) }
        }
    }

    private fun notices(call: Invocation) {
        val notices = ReportNotices.newBuilder().setShown(call.bool("shown"))
        // The answer says how it stands, so there is nothing to say yet.
        admin(call, AdminRequest.newBuilder().setReportNotices(notices)) {}
    }

    /** What became of a report, or of what a moderator did with a case; null when the outcome is about something else. */
    fun answer(outcome: AdminOutcome): ChatNote? {
        val about = "player" to outcome.subjectName
        return when (outcome.outcomeCase) {
            AdminOutcome.OutcomeCase.REPORTED -> {
                ChatNote(messages.prefixed(Message.REPORT_RECEIVED, about))
            }

            AdminOutcome.OutcomeCase.REPORT_CLOSED -> {
                val nothing = outcome.reportClosed == CaseOutcome.CASE_OUTCOME_NOTHING_FOUND
                ChatNote(
                    messages.prefixed(if (nothing) Message.REPORT_NOTHING_FOUND else Message.REPORT_HANDLED, about),
                )
            }

            AdminOutcome.OutcomeCase.CASE -> {
                ChatNote(changed(outcome.case), actions(outcome.case, UUID.fromString(outcome.playerUuid)))
            }

            AdminOutcome.OutcomeCase.REPORT_NOTICES -> {
                val shown = outcome.reportNotices
                ChatNote(messages.prefixed(if (shown) Message.REPORT_NOTICES_ON else Message.REPORT_NOTICES_OFF))
            }

            else -> {
                null
            }
        }
    }

    private fun changed(case: CaseInfo): RichText {
        val said = listOf("id" to case.number, "player" to case.playerName)
        return when (case.state) {
            CaseState.CASE_STATE_TAKEN -> {
                messages.prefixed(Message.CASE_TAKEN, *(said + ("moderator" to case.moderator)).toTypedArray())
            }

            CaseState.CASE_STATE_CLOSED -> {
                messages.prefixed(Message.CASE_CLOSED, *(said + ("outcome" to outcome(case))).toTypedArray())
            }

            else -> {
                messages.prefixed(Message.CASE_FREE, *said.toTypedArray())
            }
        }
    }

    /** What the team, or the one moderator it is about, reads of [change]; null when it tells them nothing. */
    fun news(change: CaseChanged): ChatNote? {
        val said = arrayOf("id" to change.number, "player" to change.playerName)
        return when (change.newsCase) {
            CaseChanged.NewsCase.REPORTED -> {
                val report = change.reported
                val line =
                    messages.prefixed(
                        Message.CASE_REPORTED,
                        *said,
                        "reporter" to report.reporterName,
                        "reason" to report.reason,
                    ) + counted(report.reports) + heldBy(report.moderator)
                ChatNote(line, if (report.moderator.isEmpty()) listOf(take(change.number)) else emptyList())
            }

            CaseChanged.NewsCase.FREED -> {
                ChatNote(messages.prefixed(Message.CASE_FREED, *said), listOf(take(change.number)))
            }

            CaseChanged.NewsCase.ASSIGNED -> {
                val reader = UUID.fromString(change.assigned.playerUuid)
                val theirs = theirs(change.number, change.playerName, reader)
                ChatNote(messages.prefixed(Message.CASE_ASSIGNED, *said), theirs)
            }

            CaseChanged.NewsCase.NEWS_NOT_SET, null -> {
                null
            }
        }
    }

    private fun actions(
        case: CaseInfo,
        reader: UUID?,
    ): List<ChatAction> =
        when {
            case.state == CaseState.CASE_STATE_OPEN -> listOf(take(case.number))
            case.state != CaseState.CASE_STATE_TAKEN -> emptyList()
            reader != null && case.moderatorUuid == reader.toString() -> theirs(case.number, case.playerName, reader)
            else -> emptyList()
        }

    private fun take(number: Long) = action(Message.CASE_ACTION_TAKE, "$REPORTS take $number")

    // Neither a punishment nor an end is decided by one click.
    private fun theirs(
        number: Long,
        player: String,
        reader: UUID,
    ) = listOfNotNull(
        action(Message.CASE_ACTION_PUNISH, "${ModerationCommands.PUNISH} $player ").takeIf { mayPunish(reader) },
        action(Message.CASE_ACTION_CLOSE, "$REPORTS $CLOSE $number "),
        action(Message.CASE_ACTION_RELEASE, "$REPORTS release $number"),
    )

    private fun mayPunish(reader: UUID) = ModerationCommands.PUNISHING.any { hasPermission(reader, it) }

    /** One that ends in a space still needs something typed. */
    private fun action(
        text: Message,
        command: String,
    ) = ChatAction(messages.text(text), "/ogcloud $command", runs = !command.endsWith(' '))

    private enum class Outcome(
        val typed: String,
        val proto: CaseOutcome,
        val text: Message,
    ) {
        PUNISHED("punished", CaseOutcome.CASE_OUTCOME_PUNISHED, Message.CASE_OUTCOME_PUNISHED),
        HANDLED("handled", CaseOutcome.CASE_OUTCOME_HANDLED, Message.CASE_OUTCOME_HANDLED),
        NOTHING_FOUND("nothing", CaseOutcome.CASE_OUTCOME_NOTHING_FOUND, Message.CASE_OUTCOME_NOTHING),
    }

    private companion object {
        const val REPORTS = "reports"
        const val CLOSE = "close"
        val OUTCOMES = Outcome.entries.joinToString("|") { it.typed }
    }
}
