package io.ogwars.cloud.api.ingame

import io.ogwars.cloud.apitest.ApiTest
import io.ogwars.cloud.apitest.KafkaProbe
import io.ogwars.cloud.apitest.TestPlayers
import io.ogwars.cloud.contracts.PermissionNodes
import io.ogwars.cloud.contracts.events.v1.CaseChanged
import io.ogwars.cloud.contracts.events.v1.EventMetadata
import io.ogwars.cloud.contracts.internal.v1.AdminChangeRequested
import io.ogwars.cloud.contracts.internal.v1.PluginRequest
import io.ogwars.cloud.contracts.node.v1.PluginModeration
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.player.Player
import io.ogwars.cloud.domain.punishment.Moderator
import io.ogwars.cloud.domain.punishment.PunishmentFilter
import io.ogwars.cloud.domain.punishment.PunishmentKind
import io.ogwars.cloud.domain.punishment.punishmentTemplate
import io.ogwars.cloud.domain.store.CaseStore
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
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

/** Anticheats and the like punish by a template and open cases (D-0364). */
@ApiTest
class PluginRequestsTest(
    @Autowired private val plugins: PluginRequests,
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
    private val template =
        UUID.randomUUID().let { id ->
            punishmentTemplate("Killaura $id", PunishmentKind.BAN, listOf(Duration.ofDays(1)), id = id)
                .also(templates::create)
        }

    @Test
    fun `a plugin's punishment names its group, and one that runs is not given again`() {
        val event = event()
        repeat(2) { plugins.handle(event, punish(player)) }
        plugins.handle(event(), punish(player))

        val ban = given(player).single()
        ban.issuedBy shouldBe Moderator(ACTOR, "Plugin on bedwars")
        ban.reason shouldBe template.name
        cases.openAbout(player.uuid) shouldBe null
    }

    @Test
    fun `nobody protected, unknown or by a template that is gone is punished, and nothing is given up for it`() {
        val protected = people.create(people.rank(PermissionNodes.MOD_PROTECTED))

        plugins.handle(event(), punish(protected))
        plugins.handle(event(), punish(player.copy(uuid = UUID.randomUUID())))
        plugins.handle(event(), request(player) { setPunishTemplate("Gone") })

        given(protected).shouldBeEmpty()
        given(player).shouldBeEmpty()
    }

    @Test
    fun `a plugin's report opens a case once and tells the team whose it is`() {
        val report = request(player) { setReportReason("Killaura, 14 hits in 2 s") }

        publisher.publishAndWait(
            KafkaTopics.ADMIN_CHANGE,
            player.uuid.toString(),
            AdminChangeRequested
                .newBuilder()
                .setMetadata(event())
                .setPlugin(report)
                .build(),
        )
        val case = runBlocking { eventually(WAIT) { cases.openAbout(player.uuid).shouldNotBeNull() } }
        plugins.handle(event(), report)

        cases.reports(case.id).map { it.pluginGroup to it.reason } shouldContainExactly
            listOf("bedwars" to "Killaura, 14 hits in 2 s")
        probe.received(KafkaTopics.CASE_CHANGED) {
            val change = CaseChanged.parseFrom(it)
            change.caseId == case.id.toString() && change.reported.pluginGroup == "bedwars" &&
                change.reported.reporterName.isEmpty()
        } shouldBe true
    }

    @Test
    fun `a game server names itself, since the player may be gone by now, and is heard once`() {
        val here = UUID.randomUUID()
        val event = event()
        val report =
            request(player) { setReportReason("Killaura") }
                .toBuilder()
                .setServerId(here.toString())
                .build()

        repeat(2) { plugins.handle(event, report) }

        val case = cases.openAbout(player.uuid).shouldNotBeNull()
        case.reports shouldBe 1
        cases.reportsWithoutChat(Instant.now()).single { it.caseId == case.id }.serverId shouldBe here
    }

    private fun event(): EventMetadata = metadata.create(ACTOR)

    private fun punish(whom: Player) = request(whom) { setPunishTemplate(template.name.uppercase()) }

    private fun request(
        about: Player,
        what: PluginModeration.Builder.() -> Unit,
    ): PluginRequest =
        PluginRequest
            .newBuilder()
            .setGroupId("bedwars")
            .setModeration(PluginModeration.newBuilder().setPlayerUuid(about.uuid.toString()).apply(what))
            .build()

    private fun given(to: Player) =
        punishments.list(PunishmentFilter(to.uuid), Instant.now(), before = null, limit = 10)

    private companion object {
        val ACTOR = Actor.system("server s-1")
        val WAIT = 20.seconds
    }
}
