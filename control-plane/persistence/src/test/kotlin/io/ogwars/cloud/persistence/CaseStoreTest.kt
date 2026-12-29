package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.audit.ActorType
import io.ogwars.cloud.domain.moderation.Case
import io.ogwars.cloud.domain.moderation.CaseClosing
import io.ogwars.cloud.domain.moderation.CaseComment
import io.ogwars.cloud.domain.moderation.CaseFilter
import io.ogwars.cloud.domain.moderation.CaseHolder
import io.ogwars.cloud.domain.moderation.CaseOutcome
import io.ogwars.cloud.domain.moderation.CaseState
import io.ogwars.cloud.domain.moderation.ChatLine
import io.ogwars.cloud.domain.moderation.MAX_PLUGIN_REPORTS
import io.ogwars.cloud.domain.permission.PlayerRank
import io.ogwars.cloud.domain.privacy.Person
import io.ogwars.cloud.domain.punishment.Moderator
import io.ogwars.cloud.domain.punishment.PunishmentKind
import io.ogwars.cloud.domain.punishment.Sentence
import io.ogwars.cloud.domain.store.AlreadyReportedException
import io.ogwars.cloud.domain.store.CaseStore
import io.ogwars.cloud.domain.store.MentionPlace
import io.ogwars.cloud.domain.store.NewReport
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.PseudonymStore
import io.ogwars.cloud.domain.store.PunishmentStore
import io.ogwars.cloud.domain.store.ReportOutcome
import io.ogwars.cloud.domain.store.StaleUpdateException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

@PersistenceTest
class CaseStoreTest(
    @Autowired private val cases: CaseStore,
    @Autowired private val players: PlayerStore,
    @Autowired private val punishments: PunishmentStore,
    @Autowired private val pseudonyms: PseudonymStore,
    @Autowired private val transactions: TransactionTemplate,
) {
    private val steve = UUID.randomUUID()
    private val rita = UUID.randomUUID()
    private val thorsten = UUID.randomUUID()
    private val alexId = UUID.randomUUID()
    private val alexPlays = UUID.randomUUID()
    private val alex = CaseHolder(Moderator(Actor(ActorType.USER, alexId.toString()), "Alex"), alexPlays)
    private var ids = 0L

    @BeforeEach
    fun players() {
        mapOf(steve to "Steve", rita to "Rita", thorsten to "Thorsten").forEach { (uuid, name) ->
            players.recordSeen(uuid, name, NOW, PlayerRank(uuid, "default", null))
        }
    }

    @Test
    fun `whoever reports the same player meanwhile joins the case, and later ones open another`() {
        val first = report(steve, rita, "Cheating")
        val joined = report(steve, thorsten, "Spam")
        joined.id shouldBe first.id
        joined.reports shouldBe 2
        joined.reasons shouldContainExactly listOf("Cheating", "Spam")
        joined.state shouldBe CaseState.OPEN
        cases.reports(first.id).map { it.reporterName to it.reason } shouldContainExactly
            listOf("Rita" to "Cheating", "Thorsten" to "Spam")

        close(joined)
        val next = report(steve, rita, "Cheating")

        next.id shouldNotBe first.id
        cases.openAbout(steve)?.id shouldBe next.id
        cases.countReports(rita, NOW.minusSeconds(1)) shouldBe 2
        cases.countReports(rita, NOW) shouldBe 0
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun `a report of the moment a case is closed opens a new one`() {
        try {
            val case = report(steve, rita, "Cheating")
            lateinit var late: CompletableFuture<Case>
            transactions.executeWithoutResult {
                close(case)
                late = CompletableFuture.supplyAsync { report(steve, thorsten, "Spam") }
                // It has to wait for the commit below.
                shouldThrow<TimeoutException> { late.get(300, TimeUnit.MILLISECONDS) }
            }

            late.get().id shouldNotBe case.id
            cases.reports(case.id).map { it.reason } shouldContainExactly listOf("Cheating")
        } finally {
            listOf(steve, rita, thorsten).forEach(players::delete)
        }
    }

    @Test
    fun `the same report counts once`() {
        val report = NewReport(nextId(), rita, "Cheating", NOW)
        val case = cases.report(nextId(), steve, report)

        cases.report(nextId(), steve, report) shouldBe case
        cases.findByReport(report.id) shouldBe case
        shouldThrow<AlreadyReportedException> { report(steve, rita, "Cheating") }
        shouldThrow<NoSuchElementException> { report(UUID.randomUUID(), rita, "Cheating") }
    }

    @Test
    fun `what a chat rule held back stands in place of a reporter, as often as it happens`() {
        val case = report(steve, rita, "Spam")
        repeat(2) {
            cases.report(nextId(), steve, NewReport(nextId(), null, "Insults", NOW, heldBack = "Rita is an idiot"))
        }

        cases.reports(case.id).map { it.heldBack to it.reporterName } shouldContainExactly
            listOf(null to "Rita", "Rita is an idiot" to null, "Rita is an idiot" to null)
        cases.find(case.id)?.reasons.orEmpty() shouldContainExactlyInAnyOrder listOf("Spam", "Insults")
        cases.heldBackOf(steve).map { it.reason } shouldContainExactly listOf("Insults", "Insults")
        cases.heldBackOf(rita).shouldBeEmpty()

        val named = Person(rita.toString(), setOf("Rita"))
        pseudonyms.mentions(named).shouldBeEmpty()
        players.delete(rita)
        pseudonyms.pseudonymise(named, "erased-1")
        cases.reports(case.id).mapNotNull { it.heldBack }.distinct() shouldBe listOf("erased-1 is an idiot")
    }

    @Test
    fun `a plugin's report joins the case once, and names nobody who was erased`() {
        val case = report(steve, rita, "Killaura")
        listOf("bedwars", "lobby").map { byPlugin(it, "Killaura on Rita").id } shouldContainExactly
            listOf(case.id, case.id)
        shouldThrow<AlreadyReportedException> { byPlugin("bedwars", "Killaura on Rita") }

        cases.reports(case.id).map { it.pluginGroup } shouldContainExactlyInAnyOrder listOf(null, "bedwars", "lobby")
        val named = Person(rita.toString(), setOf("Rita"))
        pseudonyms.mentions(named).map { it.place to it.text }.distinct() shouldContainExactly
            listOf(MentionPlace.PLUGIN_REPORT to "Killaura on Rita")
        pseudonyms.pseudonymise(named, "erased-1")
        cases.find(case.id)?.reasons.orEmpty() shouldContainExactlyInAnyOrder
            listOf("Killaura", "Killaura on erased-1")
    }

    @Test
    fun `an erasure passes over a plugin's reasons that only named somebody differently`() {
        val case = report(steve, rita, "Killaura")
        listOf("Teaming with Rita", "Teaming with rita", "Teaming with $rita").forEach { byPlugin("bedwars", it) }

        pseudonyms.pseudonymise(Person(rita.toString(), setOf("Rita")), "erased-1")

        cases.reports(case.id).filter { it.pluginGroup != null }.map { it.reason } shouldContainExactly
            List(3) { "Teaming with erased-1" }
    }

    @Test
    fun `a group's plugins add only so much to one case`() {
        val case = byPlugin("bedwars", "Killaura")
        repeat(MAX_PLUGIN_REPORTS - 1) { byPlugin("bedwars", "Killaura, $it hits") }

        shouldThrow<AlreadyReportedException> { byPlugin("bedwars", "Killaura, 99 hits") }
        byPlugin("lobby", "Killaura").id shouldBe case.id
        report(steve, rita, "Cheating").reports shouldBe MAX_PLUGIN_REPORTS + 2
    }

    @Test
    fun `the chat of players' reports comes before that of plugins'`() {
        val byPlugin = byPlugin("bedwars", "Killaura")
        val byPlayer =
            cases.report(nextId(), thorsten, NewReport(nextId(), rita, "Spam", NOW.plusSeconds(3)))

        cases.reportsWithoutChat(NOW.plusSeconds(5)).map { it.caseId } shouldContainExactly
            listOf(byPlayer.id, byPlugin.id)
    }

    private fun byPlugin(
        group: String,
        reason: String,
    ) = cases.report(nextId(), steve, NewReport(nextId(), null, reason, NOW, pluginGroup = group))

    @Test
    fun `only whoever saw it as it is changes a case`() {
        val open = report(steve, rita, "Cheating")
        val taken = cases.hold(open.id, open.version, alex, NOW)
        taken.holder shouldBe alex
        taken.state shouldBe CaseState.TAKEN
        shouldThrow<StaleUpdateException> { cases.hold(open.id, open.version, alex, NOW) }
        cases.held().map { it.case.id to it.seenAt } shouldContainExactly listOf(open.id to NOW)

        cases.holdersSeen(listOf(open.id), NOW.plusSeconds(60))
        cases.held().single().seenAt shouldBe NOW.plusSeconds(60)

        val freed = cases.hold(open.id, taken.version, null, NOW)
        freed.holder shouldBe null
        freed.takenAt shouldBe null
        val closed = close(freed)
        closed.state shouldBe CaseState.CLOSED
        closed.closing shouldBe CaseClosing(NOW, alex.who, CaseOutcome.HANDLED)
        shouldThrow<StaleUpdateException> { cases.hold(open.id, closed.version, alex, NOW) }
    }

    @Test
    fun `cases are listed newest first, by state, name and who has them`() {
        val aboutSteve = report(steve, rita, "Cheating")
        val aboutRita = report(rita, steve, "Spam")
        val taken = cases.hold(aboutRita.id, aboutRita.version, alex, NOW)
        val closed = close(report(thorsten, rita, "Spam"))

        list(CaseFilter()) shouldContainExactly listOf(closed.id, taken.id, aboutSteve.id)
        list(CaseFilter(states = setOf(CaseState.OPEN, CaseState.TAKEN))) shouldContainExactly
            listOf(taken.id, aboutSteve.id)
        list(CaseFilter(states = setOf(CaseState.CLOSED))) shouldContainExactly listOf(closed.id)
        list(CaseFilter(states = emptySet())).shouldBeEmpty()
        list(CaseFilter(namePrefix = "st")) shouldContainExactly listOf(aboutSteve.id)
        list(CaseFilter(notAbout = steve)) shouldContainExactly listOf(closed.id, taken.id)
        list(CaseFilter(playerUuid = steve)) shouldContainExactly listOf(aboutSteve.id)
        // The same person, in game this time.
        val inGame = CaseHolder(Moderator(Actor(ActorType.PLAYER, alexPlays.toString()), "Alex"), alexPlays)
        list(CaseFilter(heldBy = inGame)) shouldContainExactly listOf(taken.id)
        list(CaseFilter(heldBy = alex)) shouldContainExactly listOf(taken.id)
        list(CaseFilter(closedBy = alex.who.actor)) shouldContainExactly listOf(closed.id)
        list(CaseFilter(closedBy = inGame.who.actor)).shouldBeEmpty()
        cases.findByNumber(taken.number)?.id shouldBe taken.id
        cases.count(CaseFilter(states = setOf(CaseState.OPEN, CaseState.TAKEN), notAbout = rita)) shouldBe 1
    }

    @Test
    fun `chat is added once, by whom it was written and to whom`() {
        val case = report(steve, rita, "Spam")
        report(steve, thorsten, "Spam")
        val (first, second) = cases.reportsWithoutChat(NOW.plusSeconds(1))
        first.reporterName shouldBe "Rita"
        cases.reportsWithoutChat(NOW).shouldBeEmpty()
        val shout = line(steve, "Steve", null, "Buy now")
        val whisper = line(steve, "Steve", "rita", "You too")
        val unknown = line(UUID.randomUUID(), "Nobody", null, "Hi")

        cases.addChat(first, listOf(shout, whisper, unknown), NOW)
        cases.reports(case.id).map { it.chatAdded } shouldContainExactly listOf(true, false)
        cases.addChat(second, listOf(shout), NOW)
        cases.reportsWithoutChat(NOW.plusSeconds(60)).shouldBeEmpty()
        val again = cases.reportsWithoutChat(NOW.plusSeconds(61))
        again shouldContainExactly listOf(first, second)
        again.forEach { cases.addChat(it, listOf(shout), NOW.plusSeconds(61)) }

        val stored = listOf(shout, whisper.copy(recipientName = "Rita"))
        cases.chat(case.id) shouldContainExactly stored
        // The case is about him, and only Rita could have reported what he wrote to her.
        cases.chatOf(steve) shouldContainExactly listOf(shout, whisper.copy(recipientName = ""))
        cases.chatOf(rita) shouldContainExactly stored.drop(1)
        cases.reportsBy(rita).map { it.caseId } shouldContainExactly listOf(case.id)
        cases.reportsWithoutChat(NOW.plusSeconds(1_000)).shouldBeEmpty()

        val counter = report(rita, steve, "Spam")
        val answer = line(rita, "Rita", "steve", "No")
        cases.addChat(cases.reportsWithoutChat(NOW.plusSeconds(1)).single(), listOf(whisper, answer), NOW)
        cases.chat(counter.id).size shouldBe 2
        cases.chatOf(steve) shouldContainExactly stored + answer.copy(recipientName = "Steve")
        cases.chatOf(rita).map { it.recipientName } shouldContainExactly listOf("Rita", "")
    }

    @Test
    fun `whom chat names finds no private messages of others in it, but an erasure does`() {
        val case = report(steve, rita, "Spam")
        val lines = listOf(line(steve, "Steve", null, "Hi Thorsten"), line(steve, "Steve", "rita", "Thorsten is dumb"))
        cases.addChat(cases.reportsWithoutChat(NOW.plusSeconds(1)).single(), lines, NOW)
        val person = Person(thorsten.toString(), setOf("Thorsten"))

        pseudonyms.mentions(person).map { it.text } shouldContainExactly listOf("Hi Thorsten")
        pseudonyms.mentions(person.copy(plays = false)).shouldBeEmpty()
        pseudonyms.pseudonymise(person.copy(plays = false), "erased-1") shouldBe 0
        pseudonyms.pseudonymise(person, "erased-1") shouldBe 2
        cases.chat(case.id).map { it.text } shouldContainExactly listOf("Hi erased-1", "erased-1 is dumb")
    }

    @Test
    fun `comments stay in order and go one by one`() {
        val case = report(steve, rita, "Spam")
        val (first, second) = listOf("Looks real", "Asked them").map { comment(case, it) }

        cases.comments(case.id) shouldContainExactly listOf(first, second)
        cases.commentsBy(alex.who.actor) shouldContainExactly listOf(first, second)
        cases.deleteComment(UUID.randomUUID(), first.id) shouldBe false
        cases.deleteComment(case.id, first.id) shouldBe true
        cases.comments(case.id) shouldContainExactly listOf(second)
        shouldThrow<NoSuchElementException> { comment(case.copy(id = UUID.randomUUID()), "Hi") }
    }

    @Test
    fun `reporters are told once, and only what is decided`() {
        val case = report(steve, rita, "Spam")
        cases.untold(rita).shouldBeEmpty()

        close(case)

        val outcome = cases.untold(rita).single()
        outcome shouldBe ReportOutcome(outcome.reportId, "Steve", CaseOutcome.HANDLED)
        cases.told(listOf(outcome.reportId), NOW)
        cases.untold(rita).shouldBeEmpty()
    }

    @Test
    fun `a punishment names its case, and outlives it`() {
        val case = report(steve, rita, "Spam")
        val given =
            punishments.add(
                nextId(),
                steve,
                alex.who,
                NOW,
                null,
                case.id,
            ) { Sentence(PunishmentKind.KICK, "Spam", null) }

        given.caseId shouldBe case.id
        punishments.find(given.id)?.caseId shouldBe case.id
        cases.delete(case.id) shouldBe true
        cases.delete(case.id) shouldBe false
        punishments.find(given.id)?.caseId shouldBe null
    }

    @Test
    fun `an erased player leaves nothing in cases, and an erased moderator no name`() {
        val aboutSteve = report(steve, rita, "Spam")
        val aboutRita = report(rita, steve, "Spam")
        comment(aboutSteve, "Rita saw it")
        val wanted = cases.reportsWithoutChat(NOW.plusSeconds(1)).first { it.caseId == aboutSteve.id }
        cases.addChat(
            wanted,
            listOf(line(rita, "Rita", null, "Stop it"), line(steve, "Steve", "Rita", "Never, rita")),
            NOW,
        )
        cases.hold(aboutSteve.id, aboutSteve.version, alex, NOW)

        players.delete(rita)
        pseudonyms.pseudonymise(Person(rita.toString(), setOf("Rita")), "erased-1")
        pseudonyms.pseudonymise(Person(alexId.toString(), setOf("Alex")), "erased-2")

        cases.find(aboutRita.id) shouldBe null
        cases.reports(aboutSteve.id).single().let { it.reporterUuid to it.reporterName } shouldBe (null to null)
        cases.chat(aboutSteve.id).map { it.text to it.recipientName } shouldContainExactly
            listOf("Never, erased-1" to "")
        val nobody = Moderator(Actor(ActorType.USER, "erased-2"), null)
        cases.comments(aboutSteve.id).single().let { it.text to it.writtenBy } shouldBe ("erased-1 saw it" to nobody)
        cases.find(aboutSteve.id)?.state shouldBe CaseState.OPEN
    }

    private fun list(filter: CaseFilter) = cases.list(filter, before = null, limit = 10).map(Case::id)

    private fun report(
        player: UUID,
        by: UUID,
        reason: String,
    ) = cases.report(nextId(), player, NewReport(nextId(), by, reason, NOW))

    private fun close(case: Case) = cases.close(case.id, case.version, CaseClosing(NOW, alex.who, CaseOutcome.HANDLED))

    private fun comment(
        case: Case,
        text: String,
    ) = cases.addComment(CaseComment(nextId(), case.id, text, alex.who, NOW))

    private fun line(
        player: UUID,
        name: String,
        to: String?,
        text: String,
    ) = ChatLine(nextId(), player, name, "lobby-1", to, text, NOW)

    /** In order, as the UUIDv7 of real ones. */
    private fun nextId() = UUID(0L, ++ids)
}
