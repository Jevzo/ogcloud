package io.ogwars.cloud.node.core.command

import io.ogwars.cloud.contracts.NodeErrors
import io.ogwars.cloud.contracts.PermissionNodes
import io.ogwars.cloud.contracts.events.v1.AdminOutcome
import io.ogwars.cloud.contracts.events.v1.CaseInfo
import io.ogwars.cloud.contracts.events.v1.CaseOutcome
import io.ogwars.cloud.contracts.events.v1.CaseState
import io.ogwars.cloud.contracts.events.v1.PunishmentKind
import io.ogwars.cloud.contracts.events.v1.PunishmentKind.PUNISHMENT_KIND_BAN
import io.ogwars.cloud.contracts.events.v1.PunishmentKind.PUNISHMENT_KIND_KICK
import io.ogwars.cloud.contracts.events.v1.PunishmentKind.PUNISHMENT_KIND_MUTE
import io.ogwars.cloud.contracts.node.v1.AdminRequestResult
import io.ogwars.cloud.contracts.node.v1.GetPunishmentsResponse
import io.ogwars.cloud.contracts.node.v1.PlayerNote
import io.ogwars.cloud.contracts.node.v1.PunishmentStep
import io.ogwars.cloud.contracts.node.v1.PunishmentTemplate
import io.ogwars.cloud.contracts.node.v1.SecondAccount
import io.ogwars.cloud.contracts.toProtoDuration
import io.ogwars.cloud.contracts.toTimestamp
import io.ogwars.cloud.node.client.SessionListener
import io.ogwars.cloud.node.core.moderation.PunishmentTexts
import io.ogwars.cloud.node.core.moderation.moderationSettings
import io.ogwars.cloud.node.core.moderation.punishment
import io.ogwars.cloud.node.core.query.FakeQueries
import io.ogwars.cloud.node.core.runtime.FakeSession
import io.ogwars.cloud.node.core.runtime.OnlinePlayer
import io.ogwars.cloud.node.core.state.NetworkState
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.text.StoredTexts
import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.text.toPlain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class ModerationCommandsTest {
    private val now = Instant.parse("2026-12-28T17:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val messages = Messages.load()
    private val network = NetworkState().apply { update(moderationSettings(1)) }
    private val queries = FakeQueries()
    private val session = FakeSession(mockk<SessionListener>())
    private val commands =
        ModerationCommands(
            messages,
            PunishmentTexts(messages, StoredTexts(), network, clock),
            queries,
            CaseCommands(messages, queries, session, mockk(), { emptyList() }, { _, _ -> false }),
            session,
            { listOf(OnlinePlayer(UUID.randomUUID(), "Steve", null)) },
            clock,
        )
    private val tree = CommandTree(messages, commands.subcommands, Message.INFO)
    private val moderator = RecordingSender(PermissionNodes.WILDCARD)

    init {
        queries.templates += template("Spam", PUNISHMENT_KIND_MUTE, Duration.ofHours(1), Duration.ofDays(1))
        queries.templates += template("Ban evasion", PUNISHMENT_KIND_BAN, Duration.ofDays(30), null)
        queries.templates += template("Bad name", PUNISHMENT_KIND_KICK)
    }

    private fun template(
        name: String,
        kind: PunishmentKind,
        vararg steps: Duration?,
    ) = PunishmentTemplate
        .newBuilder()
        .setName(name)
        .setKind(kind)
        .addAllSteps(
            steps.map { step ->
                PunishmentStep.newBuilder().apply { step?.let { setDuration(it.toProtoDuration()) } }.build()
            },
        ).build()

    private fun run(
        line: String,
        by: RecordingSender = moderator,
    ) = tree.execute(by, line.split(" "))

    private fun complete(
        line: String,
        by: RecordingSender = moderator,
    ) = tree.complete(by, line.split(" "))

    @Test
    fun `without a punishment the ones to choose are listed, each to click`() {
        run("punish Steve")

        moderator.replies shouldContainExactly listOf("Punish Steve for:")
        moderator.clicks shouldContainExactly
            listOf(
                "- Bad name (kick)" to "/ogcloud punish Steve Bad name...",
                "- Ban evasion (ban: 30 days, for ever)" to "/ogcloud punish Steve Ban evasion...",
                "- Spam (mute: 1 hour, 1 day)" to "/ogcloud punish Steve Spam...",
                "- your own: mute <length> <reason>" to "/ogcloud punish Steve mute ...",
                "- your own: kick <reason>" to "/ogcloud punish Steve kick ...",
                "- your own: ban <length> <reason>" to "/ogcloud punish Steve ban ...",
            )
        session.adminRequests shouldBe emptyList()
    }

    @Test
    fun `moderators see and complete only what they may give`() {
        val muting = RecordingSender(PermissionNodes.MOD_MUTE)
        val lifting = RecordingSender(PermissionNodes.MOD_LIFT)

        run("punish Steve", muting)
        muting.clicks shouldContainExactly listOf("- Spam (mute: 1 hour, 1 day)" to "/ogcloud punish Steve Spam...")
        complete("punish Steve ", muting) shouldContainExactly listOf("Spam")
        complete("punish Steve ") shouldContainExactly listOf("Bad name", "Ban evasion", "Spam", "ban", "kick", "mute")
        complete("punish Steve ban ev") shouldContainExactly listOf("evasion")

        run("punish Steve", RecordingSender(PermissionNodes.MOD_BAN).also { queries.templates.clear() })
        run("punish Steve", lifting)
        lifting.replies shouldContainExactly listOf("You may not do that.")
    }

    @Test
    fun `a template is named whatever its case, also one that begins like a kind of punishment`() {
        run("punish Steve spam")
        run("punish Steve ban evasion")

        val orders = session.adminRequests.map { it.punish }
        orders.map { it.playerName to it.templateName } shouldContainExactly
            listOf("Steve" to "Spam", "Steve" to "Ban evasion")
        session.adminRequests.first().actingPlayerUuid shouldBe moderator.player.toString()
        moderator.replies shouldContainExactly List(2) { "Punishing Steve..." }
    }

    @Test
    fun `a punishment of one's own has a kind, a length and a reason`() {
        run("punish Steve mute 1d12h Being  rude")
        run("punish Steve BAN -1 Cheating")
        run("punish Steve kick Away for hours")

        val (mute, ban, kick) = session.adminRequests.map { it.punish.custom }
        mute.kind shouldBe PUNISHMENT_KIND_MUTE
        mute.duration.seconds shouldBe Duration.ofHours(36).seconds
        mute.reason shouldBe "Being rude"
        ban.kind shouldBe PUNISHMENT_KIND_BAN
        ban.hasDuration() shouldBe false
        kick.kind shouldBe PUNISHMENT_KIND_KICK
        kick.reason shouldBe "Away for hours"
    }

    @Test
    fun `what cannot be a punishment is refused before it leaves`() {
        run("punish Steve Flying")
        run("punish Steve mute 1x Spam")
        run("punish Steve mute 1d")
        run("punish Steve kick")

        session.adminRequests shouldBe emptyList()
        moderator.replies shouldContainExactly
            listOf(
                "There is no punishment 'Flying'. See them with /ogcloud punish Steve.",
                messages.text(Message.DURATION_INVALID, "duration" to "1x").toPlain(),
                "Usage: /ogcloud punish Steve mute <length> <reason>",
                "Usage: /ogcloud punish Steve kick <reason>",
            )
    }

    @Test
    fun `mutes and bans are lifted, kicks are not`() {
        run("lift Steve ban")
        run("lift Steve kick")

        val lift = session.adminRequests.single().lift
        lift.playerName to lift.kind shouldBe ("Steve" to PUNISHMENT_KIND_BAN)
        moderator.replies shouldContainExactly
            listOf("Lifting that for Steve...", "Usage: /ogcloud lift Steve mute|ban")
        complete("lift Steve ") shouldContainExactly listOf("ban", "mute")
    }

    @Test
    fun `the gateway's refusal is told in words`() {
        session.adminResult = AdminRequestResult.newBuilder().setError(NodeErrors.NOT_PERMITTED).build()

        run("punish Steve Spam")

        moderator.replies shouldContainExactly listOf("Failed: you lack the permission")
    }

    @Test
    fun `the history shows what runs, what was lifted and what is over`() {
        val day = Duration.ofDays(1)
        queries.punishments["Steve"] =
            GetPunishmentsResponse
                .newBuilder()
                .setPlayerName("Steve")
                .addPunishments(punishment(PUNISHMENT_KIND_BAN, now, null, 4))
                .addPunishments(punishment(PUNISHMENT_KIND_MUTE, now, day, 3) { setLiftedAt(now.toTimestamp()) })
                .addPunishments(punishment(PUNISHMENT_KIND_MUTE, now.minus(day), day, 2))
                .addPunishments(punishment(PUNISHMENT_KIND_KICK, now, null, 1))
                .build()
        val note = PlayerNote.newBuilder().setText("Says it was\nthe brother").setWrittenAt(now.toTimestamp())
        queries.punishments["Alex"] =
            GetPunishmentsResponse
                .newBuilder()
                .setPlayerName("Alex")
                .addNotes(note.setModerator("Rita"))
                .build()

        val same = SecondAccount.newBuilder().setPlayerName("Nova").setJoinedAt(now.toTimestamp())
        queries.punishments["Kim"] =
            GetPunishmentsResponse
                .newBuilder()
                .setPlayerName("Kim")
                .addSecondAccounts(same)
                .addSecondAccounts(same.setPlayerName("Lee").setBan(punishment(PUNISHMENT_KIND_BAN, now, day)))
                .build()

        val case = CaseInfo.newBuilder().addAllReasons(listOf("Spam", "Insults")).setReports(3)
        case.setOpenedAt(now.toTimestamp())
        queries.punishments["Rita"] =
            GetPunishmentsResponse
                .newBuilder()
                .setPlayerName("Rita")
                .addCases(case.setNumber(13).setState(CaseState.CASE_STATE_OPEN))
                .addCases(case.setNumber(12).setState(CaseState.CASE_STATE_TAKEN).setModerator("Alex"))
                .addCases(
                    case
                        .setNumber(11)
                        .setState(CaseState.CASE_STATE_CLOSED)
                        .setOutcome(CaseOutcome.CASE_OUTCOME_NOTHING_FOUND)
                        .setReports(1),
                ).build()

        run("history Steve")
        run("history Alex")
        run("history Rita")
        run("history Kim")
        run("history Nobody")

        moderator.replies shouldContainExactly
            listOf(
                "Last punishments of Steve:",
                "- #4 28.12.2026 18:00 ban (for ever): Spam by Alex, still runs",
                "- #3 28.12.2026 18:00 mute (1 day): Spam by Alex, lifted",
                "- #2 27.12.2026 18:00 mute (1 day): Spam by Alex, over",
                "- #1 28.12.2026 18:00 kick: Spam by Alex",
                "Alex was never punished.",
                "Notes:",
                "- 28.12.2026 18:00 Says it was the brother by Rita",
                "Rita was never punished.",
                "Cases:",
                "- #13 28.12.2026 18:00 Spam, Insults (3 reports) (nobody works on it)",
                "- #12 28.12.2026 18:00 Spam, Insults (3 reports) (Alex works on it)",
                "- #11 28.12.2026 18:00 Spam, Insults (nothing found)",
                "Kim was never punished.",
                "From the same address:",
                "- Nova, last there 28.12.2026 18:00",
                "- Lee, banned (1 day): Spam",
                "Nobody called 'Nobody' was ever here.",
            )
    }

    @Test
    fun `what the API made of it is told in one line`() {
        fun told(outcome: AdminOutcome.Builder.() -> Unit) =
            commands
                .answer(
                    AdminOutcome
                        .newBuilder()
                        .setSubjectName("Steve")
                        .apply(outcome)
                        .build(),
                ).toPlain()
                .removePrefix(PREFIX)

        val hour = Duration.ofHours(1)
        told { setPunished(punishment(PUNISHMENT_KIND_MUTE, now, hour)) } shouldBe "Muted Steve (1 hour): Spam #1042"
        told { setPunished(punishment(PUNISHMENT_KIND_BAN, now, null)) } shouldBe "Banned Steve (for ever): Spam #1042"
        told { setPunished(punishment(PUNISHMENT_KIND_KICK, now, null)) } shouldBe "Kicked Steve: Spam #1042"
        told { setLifted(PUNISHMENT_KIND_MUTE) } shouldBe "Steve can write again."
        told { setLifted(PUNISHMENT_KIND_BAN) } shouldBe "Steve may join again."
        told { setRefused(NodeErrors.PLAYER_PROTECTED) } shouldBe "Failed: that player is protected"
        told { setRefused(NodeErrors.PLAYER_OFFLINE) } shouldBe "Failed: that player is not online"
    }

    private companion object {
    }
}
