package io.ogwars.cloud.api.cases

import io.ogwars.cloud.api.ingame.InGameCases
import io.ogwars.cloud.apitest.ApiTest
import io.ogwars.cloud.apitest.InGameAdmins
import io.ogwars.cloud.apitest.KafkaProbe
import io.ogwars.cloud.apitest.OAuthHttp
import io.ogwars.cloud.apitest.TestPlayers
import io.ogwars.cloud.apitest.TestUsers
import io.ogwars.cloud.contracts.NodeErrors
import io.ogwars.cloud.contracts.PermissionNodes
import io.ogwars.cloud.contracts.events.v1.CaseChanged
import io.ogwars.cloud.contracts.events.v1.PlayerActivity
import io.ogwars.cloud.contracts.events.v1.PlayerSwitched
import io.ogwars.cloud.contracts.events.v1.TransferRequested
import io.ogwars.cloud.contracts.node.v1.CaseCommand
import io.ogwars.cloud.contracts.node.v1.HidingChange
import io.ogwars.cloud.contracts.node.v1.PlayerReport
import io.ogwars.cloud.contracts.node.v1.ReportNotices
import io.ogwars.cloud.domain.moderation.Case
import io.ogwars.cloud.domain.moderation.CaseState
import io.ogwars.cloud.domain.player.Player
import io.ogwars.cloud.domain.privacy.Person
import io.ogwars.cloud.domain.store.AuditLogStore
import io.ogwars.cloud.domain.store.CaseStore
import io.ogwars.cloud.domain.store.PermissionGroupStore
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.SessionStore
import io.ogwars.cloud.domain.store.UserPresence
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.domain.user.BuiltInRole
import io.ogwars.cloud.domain.user.WebUser
import io.ogwars.cloud.messaging.EventMetadataFactory
import io.ogwars.cloud.messaging.EventPublisher
import io.ogwars.cloud.messaging.KafkaTopics
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.security.crypto.password.PasswordEncoder
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import io.ogwars.cloud.contracts.events.v1.CaseOutcome as OutcomeMessage

/** Reports by players and the cases they become, on the dashboard and in game (D-0363). */
@ApiTest
class CasesTest(
    @LocalServerPort port: Int,
    @Autowired private val users: WebUserStore,
    @Autowired passwords: PasswordEncoder,
    @Autowired private val players: PlayerStore,
    @Autowired sessions: SessionStore,
    @Autowired ranks: PermissionGroupStore,
    @Autowired private val cases: CaseStore,
    @Autowired private val audit: AuditLogStore,
    @Autowired private val presence: UserPresence,
    @Autowired private val publisher: EventPublisher,
    @Autowired private val metadata: EventMetadataFactory,
    @Autowired private val inGame: InGameCases,
    @Value("\${ogcloud.kafka.bootstrap-servers}") kafka: String,
) {
    private val oauth = OAuthHttp(port)
    private val probe = KafkaProbe(kafka)
    private val testUsers = TestUsers(users, passwords)
    private val people = TestPlayers(players, ranks, sessions)
    private val inGameAdmins = InGameAdmins(publisher, metadata, probe)
    private val user = testUsers.create(BuiltInRole.MODERATOR.id)
    private val moderator = testUsers.token(user)
    private val reported = online()
    private val reporter = online()

    @Test
    fun `reports become one case, whoever sends them, and the team hears of each`() {
        val second = online()
        val report = inGameAdmins.eventOf(reporter)

        inGame.report(report, about(reported, CHEATING.lowercase()))
        inGame.report(report, about(reported, CHEATING.lowercase()))
        inGame.report(inGameAdmins.eventOf(second), about(reported, INSULTS))

        val case = caseAbout(reported)
        case.reports shouldBe 2
        case.reasons shouldContainExactly listOf(CHEATING, INSULTS)
        inGameAdmins.told(reporter) { it.reported && it.subjectName == reported.name } shouldBe true
        changed(case) {
            it.reported.reporterName == second.name && it.reported.reason == INSULTS && it.reported.reports == 2
        } shouldBe true

        val details = oauth.json(oauth.call("GET", "$CASES_PATH/${case.id}", moderator))
        details["chatPending"] shouldBe true
        (details["reports"] as List<*>).map { (it as Map<*, *>)["reporterName"] } shouldContainExactly
            listOf(reporter.name, second.name)
        listed("name=${reported.name.uppercase()}").map { it["number"] } shouldContainExactly
            listOf(case.number.toInt())
        audit.about(Person(reporter.uuid.toString())).shouldBeEmpty()
    }

    @Test
    fun `a report names a reason somebody configured and a player who was here lately`() {
        val longGone = people.create()

        fun refused(
            by: Player,
            report: PlayerReport,
        ): (String) -> Unit {
            inGame.report(inGameAdmins.eventOf(by), report)
            return { reason -> inGameAdmins.told(by) { it.refused == reason } shouldBe true }
        }

        refused(reporter, about(reported, "Being mean"))(NodeErrors.UNKNOWN_REASON)
        refused(reporter, about(people.create(seenAt = null), CHEATING))(NodeErrors.UNKNOWN_PLAYER)
        refused(reporter, about(reporter, CHEATING))(NodeErrors.OWN_REPORT)
        refused(reporter, about(longGone, CHEATING))(NodeErrors.NOT_SEEN_LATELY)
        inGame.report(inGameAdmins.eventOf(reporter), about(reported, CHEATING))
        refused(reporter, about(reported, CHEATING))(NodeErrors.ALREADY_REPORTED)
        repeat(2) { inGame.report(inGameAdmins.eventOf(reporter), about(online(), CHEATING)) }
        refused(reporter, about(reported, INSULTS))(NodeErrors.RATE_LIMITED)
        caseAbout(reported).reports shouldBe 1
    }

    @Test
    fun `one moderator at a time works on a case, and whoever configures moderation may step in`() {
        val case = report()
        val other = testUsers.token(testUsers.create(BuiltInRole.MODERATOR.id))
        val admin = testUsers.token(testUsers.create(BuiltInRole.ADMIN.id))

        act(case, "close", mapOf("outcome" to "HANDLED")).statusCode() shouldBe CONFLICT
        val taken = act(case, "take")
        taken.statusCode() shouldBe OK
        act(case, "take").statusCode() shouldBe OK
        val late = act(case, "take", token = other)

        val view = oauth.json(taken)
        view["state"] shouldBe "TAKEN"
        view["mine"] shouldBe true
        view["holder"] shouldBe mapOf("actor" to "user:${user.id}", "name" to user.username)
        late.statusCode() shouldBe CONFLICT
        oauth.json(late)["detail"] shouldBe "${user.username} works on case #${case.number}"
        listOf("release" to null, "close" to mapOf("outcome" to "HANDLED")).forEach { (path, body) ->
            act(case, path, body, other).statusCode() shouldBe CONFLICT
        }
        listed("mine=true").map { it["id"] } shouldContainExactly listOf(case.id.toString())

        oauth.json(act(case, "take", token = admin))["mine"] shouldBe true
        oauth.json(act(case, "release", token = admin))["state"] shouldBe "OPEN"
        changed(case) { it.hasFreed() } shouldBe true
        audit.about(Person(case.id.toString())).map { it.action }.toSet() shouldBe
            setOf("POST $CASES_PATH/{id}/take", "POST $CASES_PATH/{id}/release")
    }

    @Test
    fun `a case goes to whoever may work on it, but not to whom it is about`() {
        val case = report()
        val colleague = testUsers.create(BuiltInRole.MODERATOR.id)
        val viewer = testUsers.create(BuiltInRole.VIEWER.id)
        val inGameModerator = online(people.rank(PermissionNodes.MOD_REPORTS))
        val subject = link(testUsers.create(BuiltInRole.MODERATOR.id), reported)
        act(case, "take")

        val assignees = oauth.jsonList(oauth.call("GET", "$CASES_PATH/${case.id}/assignees", moderator))
        val around = assignees.map { it as Map<*, *> }.associate { (it["who"] as Map<*, *>)["actor"] to it["around"] }

        around["user:${user.id}"] shouldBe true
        around["user:${colleague.id}"] shouldBe false
        around["player:${inGameModerator.uuid}"] shouldBe true
        listOf("user:${viewer.id}", "user:${subject.id}", "player:${reporter.uuid}").forEach {
            around.keys shouldNotContain it
            act(case, "assign", mapOf("assignee" to it)).statusCode() shouldBe CONFLICT
        }
        act(case, "assign", mapOf("assignee" to "player:${inGameModerator.uuid}")).statusCode() shouldBe OK
        changed(case) { it.assigned.playerUuid == inGameModerator.uuid.toString() } shouldBe true
        caseAbout(reported).holder?.player shouldBe inGameModerator.uuid
        act(case, "assign", mapOf("assignee" to "user:${user.id}")).statusCode() shouldBe CONFLICT
    }

    @Test
    fun `nobody learns of a case about themselves`() {
        val case = report()
        val subject = testUsers.token(link(testUsers.create(BuiltInRole.ADMIN.id), reported))

        listed("playerUuid=${reported.uuid}", subject).shouldBeEmpty()
        oauth.call("GET", "$CASES_PATH/${case.id}", subject).statusCode() shouldBe NOT_FOUND
        act(case, "take", token = subject).statusCode() shouldBe NOT_FOUND
        oauth.call("DELETE", "$CASES_PATH/${case.id}", subject).statusCode() shouldBe NOT_FOUND

        // Nor from the audit log, while it stands and once it is gone.
        val admin = testUsers.token(testUsers.create(BuiltInRole.ADMIN.id))
        act(case, "take")
        listOf(moderator, subject).map { logged(case, it).size } shouldContainExactly listOf(1, 0)
        oauth.call("DELETE", "$CASES_PATH/${case.id}", admin).statusCode() shouldBe NO_CONTENT
        listOf(moderator, subject).map { logged(case, it).size } shouldContainExactly listOf(2, 0)

        val moderating = online(people.rank(PermissionNodes.MOD_REPORTS))
        val about = report(moderating)
        inGame.command(inGameAdmins.eventOf(moderating), command(about) { setTake(true) })
        inGameAdmins.told(moderating) { it.refused == NodeErrors.UNKNOWN_CASE } shouldBe true
    }

    @Test
    fun `what a player gets from whoever works on their case belongs to it`() {
        val case = report()
        val mute = mapOf("custom" to mapOf("kind" to "MUTE", "reason" to "Rude", "durationSeconds" to null))
        val path = "/api/v1/players/${reported.uuid}/punishments"
        oauth.json(oauth.call("POST", path, moderator, mute))["caseId"] shouldBe null
        act(case, "take")

        val given = oauth.json(oauth.call("POST", path, moderator, mute))

        given["caseId"] shouldBe case.id.toString()
        // Whoever got it reads what they got, but not that a case holds more.
        val subject = testUsers.token(link(testUsers.create(BuiltInRole.MODERATOR.id), reported))
        val own = oauth.json(oauth.call("GET", "/api/v1/punishments?playerUuid=${reported.uuid}", subject))["items"]
        (own as List<*>).map { (it as Map<*, *>)["caseId"] } shouldBe listOf(null, null)
        oauth.json(oauth.call("GET", "/api/v1/punishments/${given["id"]}", subject))["caseId"] shouldBe null
    }

    @Test
    fun `reporters hear once how it ended, at the latest on their first server`() {
        val later = people.create(seenAt = now())
        val case = report()
        act(case, "take")
        inGame.report(inGameAdmins.eventOf(later), about(reported, INSULTS))
        val held = caseAbout(reported).holder?.who?.name
        changed(case) { it.reported.reporterName == later.name && it.reported.moderator == held } shouldBe true

        val closed = act(case, "close", mapOf("outcome" to "NOTHING_FOUND"))

        oauth.json(closed)["outcome"] shouldBe "NOTHING_FOUND"
        val nothing = OutcomeMessage.CASE_OUTCOME_NOTHING_FOUND
        inGameAdmins.told(reporter) { it.reportClosed == nothing && it.subjectName == reported.name } shouldBe true
        cases.untold(reporter.uuid).shouldBeEmpty()
        cases.untold(later.uuid).map { it.playerName } shouldContainExactly listOf(reported.name)
        act(case, "close", mapOf("outcome" to "NOTHING_FOUND")).statusCode() shouldBe OK
        act(case, "close", mapOf("outcome" to "PUNISHED")).statusCode() shouldBe CONFLICT
        act(case, "take").statusCode() shouldBe CONFLICT

        people.goOnline(later)
        val landed = PlayerSwitched.newBuilder().setToServerId(UUID.randomUUID().toString())
        publisher.publishAndWait(
            KafkaTopics.PLAYER_ACTIVITY,
            later.uuid.toString(),
            PlayerActivity
                .newBuilder()
                .setMetadata(inGameAdmins.eventOf(later))
                .setPlayerUuid(later.uuid.toString())
                .setSwitched(landed)
                .build(),
        )

        inGameAdmins.told(later) { it.reportClosed == nothing } shouldBe true
        report()
        caseAbout(reported).number shouldBeGreaterThan case.number
    }

    @Test
    fun `moderators work on cases in game as they do on the dashboard`() {
        val rank = people.rank(PermissionNodes.MOD_REPORTS)
        val (first, second) = List(2) { online(rank) }
        val case = report()

        inGameAdmins.ask(first) { setCaseCommand(command(case) { setTake(true) }) }
        inGameAdmins.told(first) { it.case.number == case.number && it.case.moderator == first.name } shouldBe true
        inGameAdmins.ask(second) { setCaseCommand(command(case) { setTake(true) }) }
        inGameAdmins.told(second) { it.refused == NodeErrors.CASE_TAKEN } shouldBe true
        inGameAdmins.ask(first) { setCaseCommand(command(case) { setAssignTo(reporter.name) }) }
        inGameAdmins.told(first) { it.refused == NodeErrors.NOT_MODERATOR } shouldBe true
        inGameAdmins.ask(first) { setCaseCommand(command(case) { setAssignTo(second.name.lowercase()) }) }
        inGameAdmins.told(first) { it.case.moderator == second.name } shouldBe true
        inGameAdmins.ask(first) { setCaseCommand(command(case) { setRelease(true) }) }
        inGameAdmins.told(first) { it.refused == NodeErrors.CASE_NOT_YOURS } shouldBe true
        inGameAdmins.ask(second) {
            setCaseCommand(command(case) { setClose(OutcomeMessage.CASE_OUTCOME_HANDLED) })
        }

        inGameAdmins.told(second) { it.case.outcome == OutcomeMessage.CASE_OUTCOME_HANDLED } shouldBe true
        cases.find(case.id)?.state shouldBe CaseState.CLOSED
        audit.about(Person(case.id.toString())).map { it.action to it.metadata } shouldContainExactly
            listOf(
                "POST $CASES_PATH/{id}/close" to mapOf("outcome" to "HANDLED"),
                "POST $CASES_PATH/{id}/assign" to mapOf("assignee" to "player:${second.uuid}"),
                "POST $CASES_PATH/{id}/take" to emptyMap(),
            )
    }

    @Test
    fun `whoever took a case in game goes on with it at the dashboard`() {
        val player = online(people.rank(PermissionNodes.MOD_REPORTS))
        link(user, player)
        val case = report()
        inGame.command(inGameAdmins.eventOf(player), command(case) { setTake(true) })

        val closed = act(case, "close", mapOf("outcome" to "HANDLED"))

        closed.statusCode() shouldBe OK
        oauth.json(closed)["closedBy"] shouldBe mapOf("actor" to "user:${user.id}", "name" to user.username)
    }

    @Test
    fun `moderators switch the messages about reports off for themselves`() {
        inGameAdmins.ask(reporter) { setReportNotices(ReportNotices.newBuilder().setShown(false)) }

        inGameAdmins.told(reporter) { it.hasReportNotices() && !it.reportNotices } shouldBe true
        players.find(reporter.uuid).shouldNotBeNull().reportNotices shouldBe false
    }

    @Test
    fun `a moderator is taken beside the player a case is about, hidden`() {
        val vanishing = people.rank(PermissionNodes.MOD_REPORTS, PermissionNodes.MOD_VANISH)
        val player = online(vanishing)
        val server = UUID.randomUUID()
        val case = report()

        fun refused(why: String) {
            val answer = act(case, "join")
            answer.statusCode() shouldBe CONFLICT
            oauth.json(answer)["detail"] shouldBe why
        }
        refused("Link your Minecraft account to join players")
        link(user, online())
        val plain =
            users
                .find(user.id)
                .shouldNotBeNull()
                .value.linkedPlayerUuid
        refused("The rank of ${players.find(plain.shouldNotBeNull())?.name} lacks ${PermissionNodes.MOD_VANISH}")
        val away = people.create(vanishing, seenAt = now())
        link(user, away)
        refused("Join the network as ${away.name} first")
        link(user, player)
        refused("${reported.name} is not online")
        players.find(player.uuid).shouldNotBeNull().hidden shouldBe false

        people.goOnline(reported, server)
        act(case, "join").statusCode() shouldBe ACCEPTED

        val hidden = players.find(player.uuid).shouldNotBeNull()
        hidden.hidden shouldBe true
        broughtBeside(player, hidden.rankVersion, server) shouldBe true
        audit.about(Person(case.id.toString())).map { it.action } shouldContainExactly
            listOf("POST $CASES_PATH/{id}/join")

        inGame.command(inGameAdmins.eventOf(player), command(case) { setJoin(true) })
        inGameAdmins.told(player) { it.joining && it.subjectName == reported.name } shouldBe true
        act(case, "take")
        act(case, "close", mapOf("outcome" to "HANDLED"))
        act(case, "join").statusCode() shouldBe CONFLICT
    }

    @Test
    fun `whoever hides is gone for players after an hour, whenever they came, until they show themselves again`() {
        val justCame = online(people.rank(PermissionNodes.MOD_VANISH))
        players.setHidden(justCame.uuid, true, now().minus(Duration.ofHours(2)))

        inGame.report(inGameAdmins.eventOf(reporter), about(justCame, CHEATING))

        inGameAdmins.told(reporter) { it.refused == NodeErrors.NOT_SEEN_LATELY } shouldBe true
        inGameAdmins.ask(justCame) { setHiding(HidingChange.newBuilder().setHidden(false)) }
        inGameAdmins.told(justCame) { it.hasHidden() && !it.hidden } shouldBe true
        inGameAdmins.ask(justCame) { setHiding(HidingChange.newBuilder().setHidden(true)) }
        inGameAdmins.told(justCame) { it.hasHidden() && it.hidden } shouldBe true
        report(justCame).playerUuid shouldBe justCame.uuid
    }

    @Test
    fun `whoever lost the rank to hide can be reported, as everybody sees them`() {
        val demoted = online(people.rank(PermissionNodes.MOD_REPORTS))
        players.setHidden(demoted.uuid, true, now().minus(Duration.ofHours(2)))

        report(demoted).playerUuid shouldBe demoted.uuid
    }

    @Test
    fun `comments stay in the team, and a deleted case takes them along`() {
        val case = report()
        val viewer = testUsers.token(testUsers.create(BuiltInRole.VIEWER.id))
        val path = "$CASES_PATH/${case.id}/comments"

        val written = oauth.call("POST", path, moderator, mapOf("text" to " Asked them\r\nSaid no "))

        written.statusCode() shouldBe CREATED
        val comment = oauth.json(written)
        comment["text"] shouldBe "Asked them\nSaid no"
        oauth.json(oauth.call("GET", "$CASES_PATH/${case.id}", viewer))["comments"] shouldBe listOf(comment)
        oauth.call("POST", path, viewer, mapOf("text" to "Hi")).statusCode() shouldBe FORBIDDEN
        oauth.call("POST", path, moderator, mapOf("text" to " ")).statusCode() shouldBe BAD_REQUEST
        oauth.call("DELETE", "$path/${comment["id"]}", moderator).statusCode() shouldBe NO_CONTENT
        oauth.call("DELETE", "$path/${comment["id"]}", moderator).statusCode() shouldBe NOT_FOUND

        val admin = testUsers.token(testUsers.create(BuiltInRole.ADMIN.id))
        oauth.call("DELETE", "$CASES_PATH/${case.id}", moderator).statusCode() shouldBe FORBIDDEN
        oauth.call("DELETE", "$CASES_PATH/${case.id}", admin).statusCode() shouldBe NO_CONTENT
        oauth.call("GET", "$CASES_PATH/${case.id}", moderator).statusCode() shouldBe NOT_FOUND
    }

    @Test
    fun `a comment is deleted by whoever wrote it, or by those who may configure`() {
        val path = "$CASES_PATH/${report().id}/comments"
        val (first, second) =
            listOf(
                "One",
                "Two",
            ).map { "$path/${oauth.json(oauth.call("POST", path, moderator, mapOf("text" to it)))["id"]}" }
        val (colleague, admin) =
            listOf(BuiltInRole.MODERATOR, BuiltInRole.ADMIN).map { testUsers.token(testUsers.create(it.id)) }

        oauth.call("DELETE", first, colleague).statusCode() shouldBe FORBIDDEN
        oauth.call("DELETE", first, moderator).statusCode() shouldBe NO_CONTENT
        oauth.call("DELETE", second, admin).statusCode() shouldBe NO_CONTENT
    }

    @Test
    fun `only who works on cases counts as being at the dashboard`() {
        val viewer = testUsers.create(BuiltInRole.VIEWER.id)
        link(user, reporter)
        // The desktop app counts them for its notifications, also when its user is long gone.
        oauth.call("GET", "$CASES_PATH/counts?background=true", moderator).statusCode() shouldBe OK
        listOf(user.id, reporter.uuid).filter(presence::isAround).shouldBeEmpty()

        counts(moderator).keys shouldBe setOf("open")
        counts(testUsers.token(viewer))

        // By the account they play with too, since they may have taken their case in game.
        listOf(user.id, reporter.uuid, viewer.id).filter(presence::isAround) shouldContainExactly
            listOf(user.id, reporter.uuid)
    }

    private fun online(rank: String = TestPlayers.DEFAULT_GROUP) =
        people.create(rank, seenAt = now()).also(people::goOnline)

    private fun link(
        user: WebUser,
        player: Player,
    ): WebUser {
        val linked = user.copy(linkedPlayerUuid = player.uuid)
        users.update(users.find(user.id).shouldNotBeNull().revision, linked)
        return linked
    }

    private fun report(about: Player = reported): Case {
        inGame.report(inGameAdmins.eventOf(reporter), about(about, CHEATING))
        return caseAbout(about)
    }

    private fun logged(
        case: Case,
        token: String,
    ) = oauth.json(
        oauth.call("GET", "/api/v1/logs/audit?targetType=cases&targetId=${case.id}", token),
    )["items"] as List<*>

    private fun caseAbout(player: Player) = cases.openAbout(player.uuid).shouldNotBeNull()

    private fun about(
        player: Player,
        reason: String,
    ) = PlayerReport
        .newBuilder()
        .setPlayerName(player.name)
        .setReason(reason)
        .build()

    private fun command(
        case: Case,
        what: CaseCommand.Builder.() -> Unit,
    ) = CaseCommand
        .newBuilder()
        .setNumber(case.number)
        .apply(what)
        .build()

    private fun act(
        case: Case,
        what: String,
        body: Map<String, Any?>? = null,
        token: String = moderator,
    ) = oauth.call("POST", "$CASES_PATH/${case.id}/$what", token, body)

    private fun counts(token: String) = oauth.json(oauth.call("GET", "$CASES_PATH/counts", token))

    private fun listed(
        filter: String,
        token: String = moderator,
    ): List<Map<*, *>> {
        val page = oauth.json(oauth.call("GET", "$CASES_PATH?$filter", token))
        return (page["items"] as List<*>).map { it as Map<*, *> }
    }

    private fun changed(
        case: Case,
        news: (CaseChanged) -> Boolean,
    ) = probe.received(KafkaTopics.CASE_CHANGED) {
        val sent = CaseChanged.parseFrom(it)
        sent.caseId == case.id.toString() && news(sent)
    }

    private fun broughtBeside(
        moderator: Player,
        hiddenSince: Long,
        server: UUID,
    ) = probe.received(KafkaTopics.PLAYER_TRANSFER) {
        val sent = TransferRequested.parseFrom(it)
        sent.playerUuid == moderator.uuid.toString() && sent.serverId == server.toString() &&
            sent.hiddenArrival.besidePlayerUuid == reported.uuid.toString() &&
            sent.hiddenArrival.profileVersion == hiddenSince
    }

    private fun now() = Instant.now().truncatedTo(ChronoUnit.MILLIS)

    private companion object {
        const val CHEATING = "Cheating"
        const val INSULTS = "Insults"
        const val OK = 200
        const val CREATED = 201
        const val ACCEPTED = 202
        const val NO_CONTENT = 204
        const val BAD_REQUEST = 400
        const val FORBIDDEN = 403
        const val NOT_FOUND = 404
        const val CONFLICT = 409
    }
}
