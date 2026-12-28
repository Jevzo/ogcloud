package io.ogwars.cloud.api.punishments

import io.ogwars.cloud.api.events.Announcements
import io.ogwars.cloud.api.events.Commands
import io.ogwars.cloud.api.ingame.InGamePunishments
import io.ogwars.cloud.apitest.ApiTest
import io.ogwars.cloud.apitest.KafkaProbe
import io.ogwars.cloud.apitest.OAuthHttp
import io.ogwars.cloud.apitest.TestUsers
import io.ogwars.cloud.contracts.NodeErrors
import io.ogwars.cloud.contracts.PermissionNodes
import io.ogwars.cloud.contracts.events.v1.AdminOutcome
import io.ogwars.cloud.contracts.events.v1.ConfigChanged
import io.ogwars.cloud.contracts.events.v1.TransferRequested
import io.ogwars.cloud.contracts.internal.v1.AdminChangeRequested
import io.ogwars.cloud.contracts.node.v1.CustomPunishment
import io.ogwars.cloud.contracts.node.v1.PunishmentLift
import io.ogwars.cloud.contracts.node.v1.PunishmentOrder
import io.ogwars.cloud.contracts.toProtoDuration
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.audit.ActorType
import io.ogwars.cloud.domain.permission.PermissionGroup
import io.ogwars.cloud.domain.permission.PlayerRank
import io.ogwars.cloud.domain.permission.RankDisplay
import io.ogwars.cloud.domain.player.Player
import io.ogwars.cloud.domain.punishment.Moderator
import io.ogwars.cloud.domain.punishment.PunishmentFilter
import io.ogwars.cloud.domain.punishment.PunishmentKind
import io.ogwars.cloud.domain.punishment.PunishmentTemplate
import io.ogwars.cloud.domain.punishment.Sentence
import io.ogwars.cloud.domain.server.T0
import io.ogwars.cloud.domain.session.PlayerSession
import io.ogwars.cloud.domain.store.AuditLogStore
import io.ogwars.cloud.domain.store.PermissionGroupStore
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.PunishmentStore
import io.ogwars.cloud.domain.store.PunishmentTemplateStore
import io.ogwars.cloud.domain.store.SessionStore
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.domain.user.ApiPermission
import io.ogwars.cloud.domain.user.BuiltInRole
import io.ogwars.cloud.livestate.toProto
import io.ogwars.cloud.messaging.EventMetadataFactory
import io.ogwars.cloud.messaging.EventPublisher
import io.ogwars.cloud.messaging.KafkaTopics
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.comparables.shouldBeBetween
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.time.Duration.Companion.seconds
import io.ogwars.cloud.contracts.events.v1.PunishmentKind as KindMessage

/** Mutes, kicks and bans, ordered on the dashboard and in game (D-0364). */
@ApiTest
class PunishmentsTest(
    @LocalServerPort port: Int,
    @Autowired users: WebUserStore,
    @Autowired passwords: PasswordEncoder,
    @Autowired private val players: PlayerStore,
    @Autowired private val sessions: SessionStore,
    @Autowired private val ranks: PermissionGroupStore,
    @Autowired private val punishments: PunishmentStore,
    @Autowired private val templates: PunishmentTemplateStore,
    @Autowired private val audit: AuditLogStore,
    @Autowired private val publisher: EventPublisher,
    @Autowired private val metadata: EventMetadataFactory,
    @Autowired private val moderators: ActingModerators,
    @Autowired private val announcements: Announcements,
    @Autowired private val transactions: TransactionTemplate,
    @Autowired private val inGame: InGamePunishments,
    @Value("\${ogcloud.kafka.bootstrap-servers}") kafka: String,
) {
    private val oauth = OAuthHttp(port)
    private val probe = KafkaProbe(kafka)
    private val testUsers = TestUsers(users, passwords)
    private val user = testUsers.create(BuiltInRole.MODERATOR.id)
    private val moderator = testUsers.token(user)
    private val player = newPlayer()
    private val by = Moderator(Actor(ActorType.USER, user.id.toString()), user.username)

    @Test
    fun `a template gives each time what its steps say, and stands in the audit log`() {
        val spam = template(steps = listOf(Duration.ofHours(1), null))
        val other = newPlayer()

        val first = punished(mapOf("templateId" to spam.id))
        val twice = punish(player, mapOf("templateId" to spam.id))
        punishments.add(UUID.randomUUID(), other.uuid, by, T0, spam.id) { spam.next(it, T0).sentence }
        val second = oauth.json(punish(other, mapOf("templateId" to spam.id)))

        first["reason"] shouldBe spam.name
        first["step"] shouldBe 1
        first["issuedBy"] shouldBe mapOf("actor" to "user:${user.id}", "name" to user.username)
        Instant
            .parse(
                first["endsAt"].toString(),
            ).shouldBeBetween(in59Minutes(), Instant.now().plus(Duration.ofHours(1)))
        twice.statusCode() shouldBe CONFLICT
        oauth.json(twice)["detail"] shouldBe "'${spam.name}' still runs for ${player.name}"
        second["step"] shouldBe 2
        second["endsAt"] shouldBe null
        announced(player) shouldBe true
        val entry = audit.about(other.uuid.toString()).single()
        entry.action shouldBe "POST $PLAYER_PUNISHMENTS_PATH"
        entry.metadata shouldBe mapOf("kind" to "MUTE", "reason" to spam.name, "endsAt" to "never")
    }

    @Test
    fun `whoever chooses a template sees what it gives this player now`() {
        val spam = template(steps = listOf(Duration.ofHours(1), Duration.ofDays(1)))
        val choice = {
            val all = oauth.jsonList(oauth.call("GET", "/api/v1/players/${player.uuid}/punishments/choices", moderator))
            all.map { it as Map<*, *> }.single { it["templateId"] == spam.id.toString() } - "templateId"
        }
        val expected = mapOf("name" to spam.name, "kind" to "MUTE")

        choice() shouldBe expected + mapOf("step" to 1, "durationSeconds" to 3_600, "running" to false)
        punished(mapOf("templateId" to spam.id))
        choice() shouldBe expected + mapOf("step" to 2, "durationSeconds" to 86_400, "running" to true)
        oauth.call("POST", "/api/v1/players/${player.uuid}/punishments/lift", moderator, mapOf("kind" to "MUTE"))
        choice() shouldBe expected + mapOf("step" to 1, "durationSeconds" to 3_600, "running" to false)
    }

    @Test
    fun `whoever may only mute reads nothing of a player's bans`() {
        val (mute, ban) = listOf(PunishmentKind.MUTE, PunishmentKind.BAN).map { template(kind = it) }
        val muting = testUsers.token(testUsers.create(), listOf(ApiPermission.PUNISHMENTS_MUTE))
        val path = "/api/v1/players/${player.uuid}/punishments/choices"

        val offered = oauth.jsonList(oauth.call("GET", path, muting)).map { (it as Map<*, *>)["templateId"] }

        offered shouldContain mute.id.toString()
        offered shouldNotContain ban.id.toString()
        oauth.call("GET", path.replace("${player.uuid}", "${UUID.randomUUID()}"), muting).statusCode() shouldBe
            NOT_FOUND
    }

    @Test
    fun `only somebody online is kicked, and only what reached the proxies stands in the history`() {
        punish(player, custom("KICK", "Bye")).statusCode() shouldBe CONFLICT
        punishments.of(player).shouldBeEmpty()

        sessions.put(PlayerSession(player.uuid, player.name, UUID.randomUUID(), null, DEFAULT_GROUP, 0, T0))
        val number = punished(custom("KICK", "Bye"))["number"]

        probe.received(KafkaTopics.PLAYER_TRANSFER) {
            val sent = TransferRequested.parseFrom(it)
            sent.playerUuid == player.uuid.toString() && sent.punishment.number.toInt() == number
        } shouldBe true
        punish(player, custom("KICK", "Bye", seconds = 60)).statusCode() shouldBe BAD_REQUEST
    }

    @Test
    fun `a kick that never reached the proxies stands in no history`() {
        sessions.put(PlayerSession(player.uuid, player.name, UUID.randomUUID(), null, DEFAULT_GROUP, 0, T0))
        val broken =
            mockk<Commands> {
                every { transferPlayer(any(), any(), any()) } throws
                    IllegalStateException("Kafka")
            }
        val service =
            Punishments(punishments, sessions, moderators, announcements, broken, transactions, UUID::randomUUID, CLOCK)
        val kick = Order.Custom(Sentence(PunishmentKind.KICK, "Bye", null))

        shouldThrow<IllegalStateException> {
            service.punish(ActingModerator(by, PunishmentRight.entries.toSet()), player, kick)
        }

        punishments.of(player).shouldBeEmpty()
    }

    @Test
    fun `an order from the game that is delivered again kicks once, and lifts nothing newer`() {
        val admin = newPlayer(rank("ogcloud.mod.*"))
        val event = metadata.create(Actor(ActorType.PLAYER, admin.uuid.toString()))
        val kick = CustomPunishment.newBuilder().setKind(KindMessage.PUNISHMENT_KIND_KICK).setReason("Bye")
        val order =
            PunishmentOrder
                .newBuilder()
                .setPlayerName(player.name)
                .setCustom(kick)
                .build()
        val session = PlayerSession(player.uuid, player.name, UUID.randomUUID(), null, DEFAULT_GROUP, 0, T0)
        sessions.put(session)
        inGame.punish(event, order)
        sessions.remove(sessions.get(player.uuid).shouldNotBeNull())

        inGame.punish(event, order)

        val number = punishments.of(player).single().number
        var answers = 0
        told(admin) { it.punished.number == number && ++answers == 2 } shouldBe true
        punished(custom("MUTE", "Rude"))
        val lifting = metadata.create(Actor(ActorType.PLAYER, admin.uuid.toString()))
        inGame.lift(lifting, liftOf(player, KindMessage.PUNISHMENT_KIND_MUTE).build())
        val newer = punished(custom("MUTE", "Rude again"))["id"]

        inGame.lift(lifting, liftOf(player, KindMessage.PUNISHMENT_KIND_MUTE).build())

        listed("running=true").map { it["id"] } shouldContainExactly listOf(newer)
    }

    @Test
    fun `a rank that ended neither punishes nor protects`() {
        val rank = rank("ogcloud.mod.*")
        val former = newPlayer()
        players.updateRank(PlayerRank(former.uuid, rank, T0))

        moderators.inGame(Actor(ActorType.PLAYER, former.uuid.toString())).rights.shouldBeEmpty()
        moderators.isProtected(players.find(former.uuid).shouldNotBeNull()) shouldBe false
    }

    @Test
    fun `each kind, a reason of one's own and the protected need a permission of their own`() {
        val spam = template(PunishmentKind.MUTE)
        val muting = testUsers.token(user, listOf(ApiPermission.PUNISHMENTS_MUTE))
        val customMuting =
            testUsers.token(
                user,
                listOf(ApiPermission.PUNISHMENTS_MUTE, ApiPermission.PUNISHMENTS_CUSTOM),
            )
        val admin = testUsers.token(testUsers.create(BuiltInRole.ADMIN.id))
        val byTemplate = mapOf("templateId" to spam.id)

        punish(player, byTemplate, muting).statusCode() shouldBe CREATED
        punish(player, custom("MUTE", "Rude", seconds = 60), muting).statusCode() shouldBe FORBIDDEN
        punish(player, custom("MUTE", "Rude", seconds = 60), customMuting).statusCode() shouldBe CREATED
        punish(player, custom("BAN", "Rude"), customMuting).statusCode() shouldBe FORBIDDEN
        lift(player, "MUTE", customMuting).statusCode() shouldBe FORBIDDEN

        val protected = newPlayer(rank("ogcloud.mod.*"))
        val refused = punish(protected, byTemplate)
        refused.statusCode() shouldBe FORBIDDEN
        oauth.json(refused)["detail"] shouldBe "${protected.name} is protected: this needs punishments:override"
        punish(protected, byTemplate, admin).statusCode() shouldBe CREATED
    }

    @Test
    fun `an order says one thing that can be done`() {
        val spam = template()
        listOf(
            emptyMap(),
            custom("MUTE", "Rude") + ("templateId" to spam.id),
            custom("MUTE", " "),
            custom("MUTE", "§cRude"),
            custom("MUTE", "Rude", seconds = 0),
            custom("BAN", "Rude", seconds = Duration.ofDays(200L * 365).toSeconds()),
        ).forEach { punish(player, it).statusCode() shouldBe BAD_REQUEST }
        punish(player, mapOf("templateId" to UUID.randomUUID())).statusCode() shouldBe NOT_FOUND
        punish(player.copy(uuid = UUID.randomUUID()), custom("BAN", "Rude")).statusCode() shouldBe NOT_FOUND
        punishments.of(player).shouldBeEmpty()
    }

    @Test
    fun `lifting ends every running one of a kind, and shortening only moves the end forward`() {
        lift(player, "MUTE").statusCode() shouldBe CONFLICT
        lift(player, "KICK").statusCode() shouldBe BAD_REQUEST
        val muted = List(2) { punished(custom("MUTE", "Rude"))["id"].toString() }
        val banned = punished(custom("BAN", "Cheats", seconds = 3_600))["id"]
        val end = Instant.now().plusSeconds(600)

        lift(player, "MUTE").statusCode() shouldBe NO_CONTENT
        val shorter = oauth.call("PUT", "$PUNISHMENTS_PATH/$banned/end", moderator, mapOf("endsAt" to end.toString()))

        shorter.statusCode() shouldBe OK
        oauth.json(shorter)["running"] shouldBe true
        listed("running=true").map { it["id"] } shouldContainExactly listOf(banned)
        listed("running=true&name=${player.name.uppercase()}").map { it["id"] } shouldContainExactly listOf(banned)
        listed("name=x${player.name}").shouldBeEmpty()
        listed("running=false").map { it["id"] } shouldContainExactly muted.reversed()
        listed("kind=MUTE").mapNotNull { (it["liftedBy"] as Map<*, *>)["name"] }.toSet() shouldBe setOf(user.username)
        val later = mapOf("endsAt" to end.plusSeconds(60).toString())
        oauth.call("PUT", "$PUNISHMENTS_PATH/$banned/end", moderator, later).statusCode() shouldBe CONFLICT
        val past = mapOf("endsAt" to T0.toString())
        oauth.call("PUT", "$PUNISHMENTS_PATH/$banned/end", moderator, past).statusCode() shouldBe BAD_REQUEST
        audit.about(player.uuid.toString()).map { it.action }.toSet() shouldBe
            setOf(
                "POST $PLAYER_PUNISHMENTS_PATH",
                "POST $PLAYER_PUNISHMENTS_PATH/lift",
                "PUT $PUNISHMENTS_PATH/{id}/end",
            )
    }

    @Test
    fun `an in-game moderator's orders land like the dashboard's, and they hear what came of them`() {
        val admin = newPlayer(rank(PermissionNodes.MOD_MUTE, PermissionNodes.MOD_CUSTOM, PermissionNodes.MOD_LIFT))
        val spam = template()
        val order = PunishmentOrder.newBuilder().setPlayerName(player.name.uppercase())

        publish(admin) { setPunish(order.setTemplateName(spam.name.lowercase())) }

        val given = soon { punishments.of(player).single() }
        given.issuedBy shouldBe Moderator(Actor(ActorType.PLAYER, admin.uuid.toString()), admin.name)
        told(admin) { it.punished.number == given.number && it.subjectName == player.name } shouldBe true
        soon { audit.about(admin.uuid.toString()).single() }.action shouldBe "POST $PLAYER_PUNISHMENTS_PATH"
        announced(player) shouldBe true

        publish(admin) { setLift(liftOf(player, KindMessage.PUNISHMENT_KIND_MUTE)) }

        told(admin) { it.lifted == KindMessage.PUNISHMENT_KIND_MUTE } shouldBe true
        punishments
            .of(player)
            .single()
            .lift
            .shouldNotBeNull()
    }

    @Test
    fun `an in-game moderator hears why nothing came of an order`() {
        val admin = newPlayer(rank(PermissionNodes.MOD_MUTE, PermissionNodes.MOD_KICK, PermissionNodes.MOD_LIFT))
        val protected = newPlayer(rank(PermissionNodes.MOD_PROTECTED))
        val (mutes, bans) = template() to template(PunishmentKind.BAN)

        fun ordered(
            of: Player,
            template: PunishmentTemplate,
        ) = PunishmentOrder.newBuilder().setPlayerName(of.name).setTemplateName(template.name)
        val own = CustomPunishment.newBuilder().setKind(KindMessage.PUNISHMENT_KIND_MUTE).setReason("Rude")

        publish(admin) { setPunish(ordered(newPlayer(seen = false), mutes)) }
        publish(admin) { setPunish(ordered(player, mutes).setTemplateName("No such template")) }
        publish(admin) { setPunish(ordered(protected, mutes)) }
        publish(admin) { setPunish(ordered(player, bans)) }
        publish(admin) { setPunish(ordered(player, template(PunishmentKind.KICK))) }
        publish(admin) { setLift(liftOf(player, KindMessage.PUNISHMENT_KIND_BAN)) }

        listOf(
            NodeErrors.UNKNOWN_PLAYER,
            NodeErrors.UNKNOWN_PUNISHMENT,
            NodeErrors.PLAYER_PROTECTED,
            NodeErrors.NOT_PERMITTED,
            NodeErrors.PLAYER_OFFLINE,
            NodeErrors.NOTHING_TO_LIFT,
        ).forEach { reason -> told(admin) { it.refused == reason } shouldBe true }

        val length = Duration.ofHours(1).toProtoDuration()
        val cheat = newPlayer(rank(PermissionNodes.WILDCARD))
        val kick = own.clone().setKind(KindMessage.PUNISHMENT_KIND_KICK).setDuration(length)
        publish(cheat) { setPunish(PunishmentOrder.newBuilder().setPlayerName(player.name).setCustom(kick)) }

        told(cheat) { it.refused == NodeErrors.INVALID } shouldBe true
        punishments.of(player).shouldBeEmpty()
        audit.about(admin.uuid.toString()).shouldBeEmpty()
    }

    private fun in59Minutes() = Instant.now().plus(Duration.ofMinutes(59))

    private fun newPlayer(
        rank: String = DEFAULT_GROUP,
        seen: Boolean = true,
    ): Player {
        val uuid = UUID.randomUUID()
        val name = "P${uuid.toString().filter(Char::isLetterOrDigit).take(SUFFIX)}"
        val held = PlayerRank(uuid, rank, null)
        return if (seen) players.recordSeen(uuid, name, T0, held) else Player(uuid, name, held, 0, T0, T0)
    }

    private fun rank(vararg nodes: String): String {
        val id = "rank-${UUID.randomUUID().toString().take(SUFFIX)}"
        val nothing = RankDisplay("", "", "", "")
        ranks.create(PermissionGroup(id, id, 0, nodes.associateWith { "" }, nothing, isDefault = false))
        return id
    }

    private fun template(
        kind: PunishmentKind = PunishmentKind.MUTE,
        steps: List<Duration?> = if (kind == PunishmentKind.KICK) emptyList() else listOf(null),
    ): PunishmentTemplate {
        val id = UUID.randomUUID()
        return PunishmentTemplate(id, "Spam ${id.toString().take(SUFFIX)}", kind, null, steps).also(templates::create)
    }

    private fun custom(
        kind: String,
        reason: String,
        seconds: Long? = null,
    ) = mapOf("custom" to mapOf("kind" to kind, "reason" to reason, "durationSeconds" to seconds))

    private fun punish(
        player: Player,
        order: Map<String, Any?>,
        token: String = moderator,
    ) = oauth.call("POST", "/api/v1/players/${player.uuid}/punishments", token, order)

    private fun punished(order: Map<String, Any?>): Map<*, *> {
        val answer = punish(player, order)
        answer.statusCode() shouldBe CREATED
        return oauth.json(answer)
    }

    private fun lift(
        player: Player,
        kind: String,
        token: String = moderator,
    ) = oauth.call("POST", "/api/v1/players/${player.uuid}/punishments/lift", token, mapOf("kind" to kind))

    private fun listed(filter: String): List<Map<*, *>> {
        val page = oauth.json(oauth.call("GET", "$PUNISHMENTS_PATH?playerUuid=${player.uuid}&$filter", moderator))
        return (page["items"] as List<*>).map { it as Map<*, *> }
    }

    private fun PunishmentStore.of(player: Player) =
        list(PunishmentFilter(player.uuid), Instant.now(), before = null, limit = 10)

    private fun liftOf(
        player: Player,
        kind: KindMessage,
    ) = PunishmentLift.newBuilder().setPlayerName(player.name).setKind(kind)

    private fun publish(
        admin: Player,
        change: AdminChangeRequested.Builder.() -> Unit,
    ) = publisher.publishAndWait(
        KafkaTopics.ADMIN_CHANGE,
        player.name.lowercase(),
        AdminChangeRequested
            .newBuilder()
            .setMetadata(metadata.create(Actor(ActorType.PLAYER, admin.uuid.toString())))
            .apply(change)
            .build(),
    )

    private fun told(
        admin: Player,
        outcome: (AdminOutcome) -> Boolean,
    ) = probe.received(KafkaTopics.ADMIN_OUTCOME) {
        val sent = AdminOutcome.parseFrom(it)
        sent.playerUuid == admin.uuid.toString() && outcome(sent)
    }

    private fun announced(player: Player) =
        probe.received(KafkaTopics.CONFIG_CHANGED) {
            ConfigChanged.parseFrom(it).playerRank.playerUuid == player.uuid.toString()
        }

    private fun <T> soon(check: suspend () -> T): T = runBlocking { eventually(WAIT) { check() } }

    private companion object {
        const val DEFAULT_GROUP = "default"
        const val SUFFIX = 8
        const val OK = 200
        const val CREATED = 201
        const val NO_CONTENT = 204
        const val BAD_REQUEST = 400
        const val FORBIDDEN = 403
        const val NOT_FOUND = 404
        const val CONFLICT = 409
        val WAIT = 30.seconds
        val CLOCK: Clock = Clock.systemUTC()
    }
}
