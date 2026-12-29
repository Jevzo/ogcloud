package io.ogwars.cloud.node.core.command

import io.ogwars.cloud.contracts.NodeErrors
import io.ogwars.cloud.contracts.PermissionNodes
import io.ogwars.cloud.contracts.events.v1.AdminOutcome
import io.ogwars.cloud.contracts.events.v1.CaseAssigned
import io.ogwars.cloud.contracts.events.v1.CaseChanged
import io.ogwars.cloud.contracts.events.v1.CaseFreed
import io.ogwars.cloud.contracts.events.v1.CaseInfo
import io.ogwars.cloud.contracts.events.v1.CaseOutcome
import io.ogwars.cloud.contracts.events.v1.CaseReported
import io.ogwars.cloud.contracts.events.v1.CaseState
import io.ogwars.cloud.contracts.node.v1.AdminRequestResult
import io.ogwars.cloud.contracts.node.v1.CaseCommand
import io.ogwars.cloud.contracts.node.v1.ListCasesResponse
import io.ogwars.cloud.node.client.SessionListener
import io.ogwars.cloud.node.core.query.FakeQueries
import io.ogwars.cloud.node.core.runtime.FakeSession
import io.ogwars.cloud.node.core.runtime.OnlinePlayer
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.visibility.Visibility
import io.ogwars.cloud.text.toPlain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import java.util.UUID

class CaseCommandsTest {
    private val messages = Messages.load()
    private val queries = FakeQueries()
    private val session = FakeSession(mockk<SessionListener>())
    private val rita = RecordingSender(PermissionNodes.MOD_REPORTS, player = RITA)
    private val allowed = mutableSetOf(PermissionNodes.MOD_KICK)
    private val visibility = mockk<Visibility> { every { isHidden(any()) } returns false }
    private val commands =
        CaseCommands(
            messages,
            queries,
            session,
            visibility,
            { listOf(OnlinePlayer(RITA, "Rita", null)) },
            { player, node -> player == RITA && node in allowed },
        )
    private val tree = CommandTree(messages, commands.subcommands, Message.INFO)

    private fun run(line: String) = tree.execute(rita, line.split(" "))

    private fun case(
        number: Long,
        moderator: String = "",
        state: CaseState = if (moderator.isEmpty()) CaseState.CASE_STATE_OPEN else CaseState.CASE_STATE_TAKEN,
        reports: Int = 1,
        outcome: CaseOutcome = CaseOutcome.CASE_OUTCOME_UNSPECIFIED,
    ) = CaseInfo
        .newBuilder()
        .setNumber(number)
        .setPlayerName("Steve")
        .setState(state)
        .setModerator(moderator)
        .setModeratorUuid(if (moderator == "Rita") RITA.toString() else "")
        .setOutcome(outcome)
        .addAllReasons(listOf("Cheating", "Insults").take(reports))
        .setReports(reports)
        .build()

    private fun outcome(change: AdminOutcome.Builder.() -> Unit): Pair<String?, List<Pair<String, String>>?> {
        val outcome =
            AdminOutcome
                .newBuilder()
                .setPlayerUuid(RITA.toString())
                .setSubjectName("Steve")
                .apply(change)
        return commands.answer(outcome.build()).read()
    }

    private fun news(change: CaseChanged.Builder.() -> Unit) =
        commands
            .news(
                CaseChanged
                    .newBuilder()
                    .setNumber(12)
                    .setPlayerName("Steve")
                    .apply(change)
                    .build(),
                RITA,
            ).read()

    private fun ChatNote?.read() = this?.text?.toPlain()?.removePrefix(PREFIX) to this?.actions?.map(::read)

    @Test
    fun `the open cases are listed with what the reader can do with each`() {
        queries.cases =
            ListCasesResponse
                .newBuilder()
                .addCases(case(12, moderator = "Rita", reports = 2))
                .addCases(case(13))
                .addCases(case(14, moderator = "Alex"))
                .setMore(3)
                .build()

        run("reports")

        rita.replies shouldContainExactly
            listOf(
                "Cases (6):",
                "- #12 Steve: Cheating, Insults (2 reports) (Rita works on it)",
                "- #13 Steve: Cheating",
                "- #14 Steve: Cheating (Alex works on it)",
                "3 more are in the dashboard.",
            )
        rita.clicks shouldContainExactly THEIRS + listOf("[Take]" to "/ogcloud reports take 13")
    }

    @Test
    fun `nothing to do, or nobody to ask, is said`() {
        run("reports")
        queries.down = true
        run("reports")

        rita.replies shouldContainExactly
            listOf("No case waits for anybody.", "Failed: OgCloud is unavailable, try again")
    }

    @Test
    fun `cases are taken, given back, handed on and closed by their number`() {
        run("reports take 12")
        run("reports release #12")
        run("reports assign 12 Alex")
        run("reports close 12 Nothing")
        run("reports notify false")

        session.adminRequests.map { it.actingPlayerUuid }.toSet() shouldBe setOf(rita.player.toString())
        session.adminRequests.take(4).map { it.caseCommand } shouldContainExactly
            listOf<CaseCommand.Builder.() -> Unit>(
                { setTake(true) },
                { setRelease(true) },
                { setAssignTo("Alex") },
                { setClose(CaseOutcome.CASE_OUTCOME_NOTHING_FOUND) },
            ).map {
                CaseCommand
                    .newBuilder()
                    .setNumber(12)
                    .apply(it)
                    .build()
            }
        session.adminRequests.last().run { hasReportNotices() to reportNotices.shown } shouldBe (true to false)
        rita.replies shouldContainExactly List(4) { "Case #12..." }
    }

    @Test
    fun `what cannot be a case or an end asks nobody, and refusals are told`() {
        run("reports take twelve")
        run("reports take 0")
        run("reports close 12 maybe")
        session.adminRequests shouldBe emptyList()
        session.adminResult = AdminRequestResult.newBuilder().setError(NodeErrors.NOT_PERMITTED).build()
        run("reports take 12")
        RecordingSender().also { tree.execute(it, listOf("reports")) }.replies shouldContainExactly
            listOf("You may not do that.")

        rita.replies shouldContainExactly
            listOf(
                "'twelve' is not the number of a case.",
                "'0' is not the number of a case.",
                "Usage: /ogcloud reports close 12 punished|handled|nothing",
                "Failed: you lack the permission",
            )
    }

    @Test
    fun `moderators and ends are completed`() {
        tree.complete(rita, "reports assign 12 ".split(" ")) shouldContainExactly listOf("Rita")
        tree.complete(rita, "reports close 12 ".split(" ")) shouldContainExactly
            listOf("handled", "nothing", "punished")
        tree.complete(RecordingSender(), listOf("rep")) shouldBe emptyList()
    }

    @Test
    fun `moderators read how a case stands now`() {
        outcome { setCase(case(12, moderator = "Rita")) } shouldBe ("Rita works on case #12 about Steve." to THEIRS)
        outcome { setCase(case(12, moderator = "Alex")) } shouldBe
            ("Alex works on case #12 about Steve." to emptyList())
        outcome { setCase(case(12)) } shouldBe
            ("Case #12 about Steve is free for others." to listOf("[Take]" to "/ogcloud reports take 12"))
        val closed = case(12, "Rita", CaseState.CASE_STATE_CLOSED, outcome = CaseOutcome.CASE_OUTCOME_HANDLED)
        outcome { setCase(closed) } shouldBe ("Case #12 about Steve is closed: handled." to emptyList())
        outcome { setReportNotices(false) }.first shouldBe "New reports no longer show in your chat."
        outcome { setReportNotices(true) }.first shouldBe "New reports show in your chat again."
    }

    @Test
    fun `reporters hear that it arrived and how it ended, without details`() {
        outcome { setReported(true) }.first shouldBe "Thank you. The team knows about Steve now."
        listOf(CaseOutcome.CASE_OUTCOME_PUNISHED, CaseOutcome.CASE_OUTCOME_HANDLED).forEach {
            outcome { setReportClosed(it) }.first shouldBe "Your report about Steve was handled. Thank you."
        }
        outcome { setReportClosed(CaseOutcome.CASE_OUTCOME_NOTHING_FOUND) }.first shouldBe
            "The team looked at your report about Steve and found nothing against the rules."
        outcome { setRefused(NodeErrors.OWN_REPORT) }.first shouldBe null
    }

    @Test
    fun `the team reads who reported whom, and takes only what nobody works on`() {
        val take = listOf("[Take]" to "/ogcloud reports take 12")
        val report = CaseReported.newBuilder().setReporterName("Alex").setReason("Insults")

        news { setReported(report.setReports(1)) } shouldBe ("Alex reported Steve: Insults #12" to take)
        news { setReported(report.setReports(3).setModerator("Rita")) } shouldBe
            ("Alex reported Steve: Insults #12 (3 reports) (Rita works on it)" to emptyList())
        news { setReported(report.setReports(1).setModerator("").setReporterName("")) } shouldBe
            ("The chat filter punished Steve: Insults #12" to take)
        news { setReported(report.setPluginGroup("bedwars")) } shouldBe
            ("A plugin on bedwars reported Steve: Insults #12" to take)
        news { setFreed(CaseFreed.getDefaultInstance()) } shouldBe
            ("Nobody works on case #12 about Steve any more." to take)
        news { setAssigned(CaseAssigned.newBuilder().setPlayerUuid(RITA.toString())) } shouldBe
            ("Case #12 about Steve is yours now." to THEIRS)
        news {} shouldBe (null to null)
    }

    @Test
    fun `only who may punish is offered to`() {
        allowed.clear()

        outcome { setCase(case(12, moderator = "Rita")) }.second shouldBe THEIRS.drop(1)
    }

    @Test
    fun `whoever may hide can join the player, before they take the case too`() {
        allowed += PermissionNodes.MOD_VANISH
        val click = "[Join]" to "/ogcloud reports join 12"
        val report =
            CaseReported
                .newBuilder()
                .setReporterName("Alex")
                .setReason("Insults")
                .setReports(1)

        news { setReported(report) }.second shouldBe listOf("[Take]" to "/ogcloud reports take 12", click)
        outcome { setCase(case(12, moderator = "Rita")) }.second shouldBe listOf(click) + THEIRS

        run("reports join 12")
        session.adminRequests
            .last()
            .caseCommand
            .run { number to join } shouldBe (12L to true)
        outcome { setJoining(true) } shouldBe
            ("You go to Steve. Only the team sees you." to listOf("[Show yourself]" to "/ogcloud vanish"))
    }

    @Test
    fun `hiding is switched by one command, whose answer says how it stands`() {
        val moderator = RecordingSender(PermissionNodes.MOD_VANISH, player = RITA)
        tree.execute(moderator, listOf("vanish"))
        every { visibility.isHidden(RITA) } returns true
        tree.execute(moderator, listOf("vanish"))
        run("vanish")

        session.adminRequests.map { it.hiding.hidden } shouldContainExactly listOf(true, false)
        rita.replies shouldContainExactly listOf("You may not do that.")
        outcome { setHidden(true) } shouldBe
            ("Only the team sees you now." to listOf("[Show yourself]" to "/ogcloud vanish"))
        outcome { setHidden(false) } shouldBe
            ("Everybody sees you again." to listOf("[Hide]" to "/ogcloud vanish"))
    }

    private companion object {
        val RITA: UUID = UUID.randomUUID()

        /** What the moderator of case 12 can click. */
        val THEIRS =
            listOf(
                "[Punish]" to "/ogcloud punish Steve ...",
                "[Close]" to "/ogcloud reports close 12 ...",
                "[Give back]" to "/ogcloud reports release 12",
            )
    }
}
