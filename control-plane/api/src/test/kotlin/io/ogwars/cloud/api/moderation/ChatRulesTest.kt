package io.ogwars.cloud.api.moderation

import io.ogwars.cloud.apitest.ApiTest
import io.ogwars.cloud.apitest.KafkaProbe
import io.ogwars.cloud.apitest.OAuthHttp
import io.ogwars.cloud.apitest.TestUsers
import io.ogwars.cloud.contracts.KafkaKeys
import io.ogwars.cloud.contracts.events.v1.ConfigChanged
import io.ogwars.cloud.domain.moderation.ChatRule
import io.ogwars.cloud.domain.moderation.RulePunishment
import io.ogwars.cloud.domain.moderation.chatRule
import io.ogwars.cloud.domain.privacy.Person
import io.ogwars.cloud.domain.punishment.punishmentTemplate
import io.ogwars.cloud.domain.store.AuditLogStore
import io.ogwars.cloud.domain.store.ChatRuleStore
import io.ogwars.cloud.domain.store.PunishmentTemplateStore
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.domain.user.BuiltInRole
import io.ogwars.cloud.messaging.KafkaTopics
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.security.crypto.password.PasswordEncoder
import java.time.Duration
import java.util.UUID

/** What nobody may write, as an admin sets it (D-0366). */
@ApiTest
class ChatRulesTest(
    @LocalServerPort port: Int,
    @Autowired users: WebUserStore,
    @Autowired passwords: PasswordEncoder,
    @Autowired private val audit: AuditLogStore,
    @Autowired private val rules: ChatRuleStore,
    @Autowired private val templates: PunishmentTemplateStore,
    @Value("\${ogcloud.kafka.bootstrap-servers}") kafka: String,
) {
    private val oauth = OAuthHttp(port)
    private val probe = KafkaProbe(kafka)
    private val testUsers = TestUsers(users, passwords)
    private val admin = testUsers.token(testUsers.create(BuiltInRole.ADMIN.id))
    private val moderator = testUsers.token(testUsers.create(BuiltInRole.MODERATOR.id))
    private val words = settings("WORDS", "words" to listOf("idiot"))

    // The other tests count on a network without any.
    @AfterEach
    fun forget() = rules.findAll().forEach { rules.delete(it.value.id) }

    @Test
    fun `rules are made, changed against their version and deleted, and the servers hear of it`() {
        val template = punishmentTemplate(id = UUID.randomUUID()).also(templates::create)
        val punishing = mapOf("templateId" to template.id.toString(), "hits" to 3, "withinMinutes" to 10)
        val made = oauth.call("POST", RULES, admin, mapOf("settings" to words + ("punishment" to punishing)))
        made.statusCode() shouldBe CREATED
        val id = oauth.json(made)["id"].toString()
        oauth.json(oauth.call("GET", "$RULES/$id", moderator))["settings"] shouldBe words + ("punishment" to punishing)
        oauth.jsonList(oauth.call("GET", RULES, moderator)).size shouldBe 1

        val change = mapOf("settings" to words + ("words" to listOf("moron", "*dumb*")), "version" to 0)
        oauth.call("PUT", "$RULES/$id", moderator, change).statusCode() shouldBe FORBIDDEN
        oauth.call("PUT", "$RULES/$id", admin, change).statusCode() shouldBe OK
        oauth.call("PUT", "$RULES/$id", admin, change).statusCode() shouldBe CONFLICT
        oauth.call("DELETE", "$RULES/$id", admin).statusCode() shouldBe NO_CONTENT
        oauth.call("GET", "$RULES/$id", admin).statusCode() shouldBe NOT_FOUND

        announced(id) { it.chatRule.deleted } shouldBe true
        audit.about(Person(id)).map { it.metadata }.single { "words" in it }["words"] shouldBe "+moron, +*dumb*, -idiot"
    }

    @Test
    fun `each kind keeps what it needs, and drops what is for others`() {
        listOf(
            settings("LINKS", "allowedAddresses" to listOf("example.com")),
            settings("REPEATS", "repeatSeconds" to 30),
            settings("CAPITALS", "capitalPercent" to 70, "capitalLetters" to 8),
        ).forEach { settings ->
            val made = oauth.call("POST", RULES, admin, mapOf("settings" to settings + ("words" to listOf("x"))))
            oauth.json(made)["settings"] shouldBe settings
        }
    }

    @Test
    fun `a rule no server could judge by is refused`() {
        listOf(
            words + ("name" to " "),
            words + ("words" to emptyList<String>()),
            words + ("words" to listOf("idiot", "IDIOT")),
            words + ("words" to listOf("***")),
            settings("LINKS", "allowedAddresses" to listOf("https://example.com")),
            settings("REPEATS"),
            settings("REPEATS", "repeatSeconds" to 601),
            settings("CAPITALS", "capitalPercent" to 70),
            settings("CAPITALS", "capitalPercent" to 101, "capitalLetters" to 8),
            words + ("punishment" to mapOf("templateId" to UUID.randomUUID(), "hits" to 3, "withinMinutes" to 10)),
        ).forEach { withClue(it) { create(it) shouldBe BAD_REQUEST } }

        create(words) shouldBe CREATED
        create(words + ("name" to "INSULTS")) shouldBe CONFLICT
        repeat(ChatRule.MAX_RULES - 1) { rules.create(chatRule("Rule $it")) }
        create(words + ("name" to "One more")) shouldBe BAD_REQUEST
    }

    @Test
    fun `a message is tried on a rule before it is saved`() {
        fun tried(
            settings: Map<String, Any?>,
            text: String,
        ) = oauth.json(oauth.call("POST", "$RULES/try", admin, mapOf("settings" to settings, "text" to text)))

        val held = mapOf("held" to true)
        tried(words + ("name" to ""), "You 1D10T") shouldBe held + ("part" to "idiot")
        tried(words, "You idea") shouldBe mapOf("held" to false, "part" to null)
        tried(settings("LINKS"), "join play.example.com") shouldBe held + ("part" to "play.example.com")
        tried(settings("REPEATS", "repeatSeconds" to 30), "gg")["held"] shouldBe false
        tried(settings("REPEATS", "repeatSeconds" to 30), "Buy now")["held"] shouldBe true
        tried(settings("CAPITALS", "capitalPercent" to 70, "capitalLetters" to 4), "STOP it")["held"] shouldBe false

        val long = mapOf("settings" to words, "text" to "x".repeat(1_025))
        oauth.call("POST", "$RULES/try", admin, long).statusCode() shouldBe BAD_REQUEST
        val asModerator = mapOf("settings" to words, "text" to "x")
        oauth.call("POST", "$RULES/try", moderator, asModerator).statusCode() shouldBe FORBIDDEN
    }

    @Test
    fun `the servers hear that a rule no longer punishes, when its template goes`() {
        val template = punishmentTemplate(id = UUID.randomUUID()).also(templates::create)
        val rule = chatRule(punishment = RulePunishment(template.id, 3, Duration.ofMinutes(10))).also(rules::create)
        rules.create(chatRule("Others"))

        val deleted = oauth.call("DELETE", "/api/v1/punishment-templates/${template.id}", admin)

        deleted.statusCode() shouldBe NO_CONTENT
        announced(rule.id.toString()) { !it.chatRule.deleted } shouldBe true
        rules.find(rule.id)?.value?.punishment shouldBe null
    }

    private fun create(settings: Map<String, Any?>) =
        oauth.call("POST", RULES, admin, mapOf("settings" to settings)).statusCode()

    private fun announced(
        rule: String,
        matches: (ConfigChanged) -> Boolean,
    ) = probe.received(KafkaTopics.CONFIG_CHANGED) {
        val change = ConfigChanged.parseFrom(it)
        change.chatRule.id == rule && change.subjectId == KafkaKeys.NETWORK_SUBJECT && matches(change)
    }

    private fun settings(
        kind: String,
        vararg own: Pair<String, Any>,
    ): Map<String, Any?> =
        mapOf(
            "name" to if (kind == "WORDS") "Insults" else kind,
            "enabled" to true,
            "kind" to kind,
            "words" to emptyList<String>(),
            "allowedAddresses" to emptyList<String>(),
            "repeatSeconds" to null,
            "capitalPercent" to null,
            "capitalLetters" to null,
            "punishment" to null,
        ) + own

    private companion object {
        const val RULES = "/api/v1/chat-rules"
        const val OK = 200
        const val CREATED = 201
        const val NO_CONTENT = 204
        const val BAD_REQUEST = 400
        const val FORBIDDEN = 403
        const val NOT_FOUND = 404
        const val CONFLICT = 409
    }
}
