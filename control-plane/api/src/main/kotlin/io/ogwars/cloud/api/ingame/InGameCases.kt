package io.ogwars.cloud.api.ingame

import io.ogwars.cloud.api.audit.AuditTrail
import io.ogwars.cloud.api.cases.CASES_PATH
import io.ogwars.cloud.api.cases.CaseJoins
import io.ogwars.cloud.api.cases.CaseWorkers
import io.ogwars.cloud.api.cases.Cases
import io.ogwars.cloud.api.events.Announcements
import io.ogwars.cloud.contracts.events.v1.EventMetadata
import io.ogwars.cloud.contracts.node.v1.CaseCommand
import io.ogwars.cloud.contracts.node.v1.CaseCommand.CommandCase
import io.ogwars.cloud.contracts.node.v1.HidingChange
import io.ogwars.cloud.contracts.node.v1.PlayerReport
import io.ogwars.cloud.contracts.node.v1.ReportNotices
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.livestate.toDomain
import io.ogwars.cloud.livestate.toProto
import io.ogwars.cloud.messaging.actor
import org.springframework.stereotype.Component
import java.util.UUID

/** Reports from the game, and what moderators do there with the cases (D-0363). */
@Component
class InGameCases(
    private val cases: Cases,
    private val workers: CaseWorkers,
    private val joins: CaseJoins,
    private val players: PlayerStore,
    private val announcements: Announcements,
    private val answers: InGameAnswers,
    private val trail: AuditTrail,
) {
    fun report(
        event: EventMetadata,
        report: PlayerReport,
    ) = answers.answer(event, report.playerName) {
        val case = cases.report(UUID.fromString(event.eventId), playerOf(event), report.playerName, report.reason)
        ({ setSubjectName(case.playerName).setReported(true) })
    }

    fun command(
        event: EventMetadata,
        command: CaseCommand,
    ) = answers.answer(event, "#${command.number}") {
        val worker = workers.inGame(event.actor())
        val id = cases.getByNumber(worker.holder, command.number).id
        val (path, details) =
            when (command.commandCase) {
                CommandCase.TAKE -> {
                    cases.take(worker, id)
                    "take" to emptyMap()
                }

                CommandCase.RELEASE -> {
                    cases.release(worker, id)
                    "release" to emptyMap()
                }

                CommandCase.ASSIGN_TO -> {
                    val to = workers.onlineByName(command.assignTo) ?: throw cases.notModerator(command.assignTo)
                    cases.assign(worker, id, to)
                    "assign" to mapOf("assignee" to to.who.actor.toString())
                }

                CommandCase.CLOSE -> {
                    val outcome = command.close.toDomain()
                    cases.close(worker, id, outcome)
                    "close" to mapOf("outcome" to outcome.name)
                }

                CommandCase.JOIN -> {
                    joins.join(worker, id)
                    "join" to emptyMap()
                }

                CommandCase.COMMAND_NOT_SET, null -> {
                    throw IllegalArgumentException("The case command says nothing")
                }
            }
        trail.record(event, "POST $CASES_PATH/{id}/$path", "cases", id.toString(), details)
        val case = cases.get(worker.holder, id)
        val joining = command.commandCase == CommandCase.JOIN
        ({ setSubjectName(case.playerName).apply { if (joining) setJoining(true) else setCase(case.toProto()) } })
    }

    /** Their own setting, so nothing for the audit log. */
    fun notices(
        event: EventMetadata,
        notices: ReportNotices,
    ) = answers.answer(event, "") {
        val player = playerOf(event)
        players.setReportNotices(player, notices.shown)
        announcements.playerProfiles(event.actor(), listOf(player))
        ({ setReportNotices(notices.shown) })
    }

    /** Their own setting too. */
    fun hide(
        event: EventMetadata,
        hiding: HidingChange,
    ) = answers.answer(event, "") {
        joins.setHidden(event.actor(), playerOf(event), hiding.hidden)
        ({ setHidden(hiding.hidden) })
    }

    private fun playerOf(event: EventMetadata) = UUID.fromString(event.actor().id)
}
