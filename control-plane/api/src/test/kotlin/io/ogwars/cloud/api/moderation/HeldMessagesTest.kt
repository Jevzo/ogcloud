package io.ogwars.cloud.api.moderation

import io.ogwars.cloud.apitest.ApiTest
import io.ogwars.cloud.apitest.KafkaProbe
import io.ogwars.cloud.apitest.TestPlayers
import io.ogwars.cloud.contracts.PermissionNodes
import io.ogwars.cloud.contracts.events.v1.CaseChanged
import io.ogwars.cloud.contracts.events.v1.ChatHeld
import io.ogwars.cloud.contracts.toTimestamp
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.moderation.CaseReport
import io.ogwars.cloud.domain.moderation.ChatRule
import io.ogwars.cloud.domain.moderation.RulePunishment
import io.ogwars.cloud.domain.moderation.chatRule
import io.ogwars.cloud.domain.player.Player
import io.ogwars.cloud.domain.punishment.Moderator
import io.ogwars.cloud.domain.punishment.Punishment
import io.ogwars.cloud.domain.punishment.PunishmentFilter
import io.ogwars.cloud.domain.punishment.PunishmentKind
import io.ogwars.cloud.domain.punishment.punishmentTemplate
import io.ogwars.cloud.domain.store.CaseStore
import io.ogwars.cloud.domain.store.ChatRuleStore
import io.ogwars.cloud.domain.store.PermissionGroupStore
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.PunishmentStore
import io.ogwars.cloud.domain.store.PunishmentTemplateStore
import io.ogwars.cloud.domain.store.SessionStore
import io.ogwars.cloud.messaging.EventMetadataFactory
import io.ogwars.cloud.messaging.EventPublisher
import io.ogwars.cloud.messaging.KafkaTopics
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

/** Whoever keeps writing what a rule holds back is punished, and the team gets a case to look at (D-0366). */
@ApiTest
class HeldMessagesTest(
    @Autowired private val messages: HeldMessages,
    @Autowired private val rules: ChatRuleStore,
    @Autowired private val templates: PunishmentTemplateStore,
    @Autowired private val punishments: PunishmentStore,
    @Autowired private val cases: CaseStore,
    @Autowired players: PlayerStore,
    @Autowired ranks: PermissionGroupStore,
    @Autowired sessions: SessionStore,
    @Autowired private val metadata: EventMetadataFactory,
    @Autowired private val publisher: EventPublisher,
    @Value("\${ogcloud.kafka.bootstrap-servers}") kafka: String,
) {
    private val probe = KafkaProbe(kafka)
    private val people = TestPlayers(players, ranks, sessions)
    private val player = people.create()
    private val server = UUID.randomUUID()
    private val now = Instant.now()

    @AfterEach
    fun forget() = rules.findAll().forEach { rules.delete(it.value.id) }

    @Test
    fun `enough messages within the time punish by the template, which opens a case with the last one`() {
        val rule = rule(hits = 3)

        listOf("one", "two", "three").forEach { publish(held(rule, player, it)) }

        val mute = runBlocking { eventually(WAIT) { given(player).single() } }
        mute.issuedBy shouldBe Moderator(Actor.system("chat-filter"), "Chat filter")
        val report = reports(player).single()
        report.heldBack shouldBe "three"
        report.reason shouldBe rule.name
        report.reporterUuid shouldBe null
        mute.caseId shouldBe report.caseId
        probe.received(KafkaTopics.CASE_CHANGED) {
            val change = CaseChanged.parseFrom(it)
            change.caseId == report.caseId.toString() && change.reported.reason == rule.name &&
                change.reported.reporterName.isEmpty()
        } shouldBe true
    }

    @Test
    fun `a message told twice counts once, and one from long ago no more`() {
        val rule = rule(hits = 3)
        val first = held(rule, player, "one")

        messages.count(held(rule, player, "long ago", at = now.minus(WITHIN).minusSeconds(1)))
        messages.count(first)
        messages.count(first)
        messages.count(held(rule, player, "two"))
        given(player).shouldBeEmpty()

        val last = held(rule, player, "three")
        messages.count(last)
        messages.count(last)

        given(player) shouldHaveSize 1
        reports(player).map { it.heldBack } shouldContainExactly listOf("three")
    }

    @Test
    fun `whom the template hit already, or a rank protects, is only held back`() {
        val rule = rule(hits = 1)
        val protected = people.create(people.rank(PermissionNodes.MOD_PROTECTED))

        messages.count(held(rule, player, "one"))
        messages.count(held(rule, player, "two"))
        messages.count(held(rule, protected, "three"))

        given(player) shouldHaveSize 1
        reports(player).map { it.heldBack } shouldContainExactly listOf("one")
        given(protected).shouldBeEmpty()
        cases.openAbout(protected.uuid) shouldBe null
    }

    @Test
    fun `a kick needs the player to be there, and joins the case that is open`() {
        val rule = rule(hits = 1, kind = PunishmentKind.KICK)

        messages.count(held(rule, player, "one"))
        cases.openAbout(player.uuid) shouldBe null
        people.goOnline(player)
        messages.count(held(rule, player, "two"))
        messages.count(held(rule, player, "three"))

        given(player) shouldHaveSize 2
        reports(player).map { it.heldBack } shouldContainExactly listOf("two", "three")
    }

    @Test
    fun `the team hears of a kick's case also when the API died before it could say so`() {
        val rule = rule(hits = 1, kind = PunishmentKind.KICK)
        people.goOnline(player)
        val last = held(rule, player, "one")

        repeat(2) { messages.count(last) }

        given(player) shouldHaveSize 1
        val case = cases.openAbout(player.uuid).shouldNotBeNull().id
        var told = 0
        probe.received(KafkaTopics.CASE_CHANGED) {
            CaseChanged.parseFrom(it).caseId == case.toString() && ++told == 2
        } shouldBe true
    }

    @Test
    fun `rules that are off, gone or only hold back punish nobody`() {
        val off = rule(hits = 1).copy(id = UUID.randomUUID(), name = "Off", enabled = false).also(rules::create)
        val holding = chatRule("Holding").also(rules::create)

        listOf(off, holding, chatRule("Gone")).forEach {
            messages.count(held(it, player, "one"))
        }

        given(player).shouldBeEmpty()
    }

    private fun rule(
        hits: Int,
        kind: PunishmentKind = PunishmentKind.MUTE,
    ): ChatRule {
        val steps = if (kind == PunishmentKind.KICK) emptyList() else listOf(Duration.ofHours(1))
        val id = UUID.randomUUID()
        templates.create(punishmentTemplate("Template $id", kind, steps, id = id))
        return chatRule("Rule ${id.toString().take(SUFFIX)}", punishment = RulePunishment(id, hits, WITHIN))
            .also(rules::create)
    }

    private fun held(
        rule: ChatRule,
        by: Player,
        text: String,
        at: Instant = now,
    ): ChatHeld =
        ChatHeld
            .newBuilder()
            .setMetadata(metadata.create(Actor.system("gateway")).toBuilder().setOccurredAt(at.toTimestamp()))
            .setServerId(server.toString())
            .setRuleId(rule.id.toString())
            .setPlayerUuid(by.uuid.toString())
            .setText(text)
            .build()

    private fun publish(held: ChatHeld) = publisher.publishAndWait(KafkaTopics.CHAT_HELD, held.playerUuid, held)

    private fun given(to: Player): List<Punishment> =
        punishments.list(PunishmentFilter(to.uuid), Instant.now(), before = null, limit = 10)

    private fun reports(about: Player): List<CaseReport> =
        cases.reports(cases.openAbout(about.uuid).shouldNotBeNull().id)

    private companion object {
        const val SUFFIX = 8
        val WITHIN: Duration = Duration.ofMinutes(10)
        val WAIT = 20.seconds
    }
}
