package io.ogwars.cloud.api.punishments

import io.ogwars.cloud.apitest.ApiTest
import io.ogwars.cloud.apitest.KafkaProbe
import io.ogwars.cloud.apitest.OAuthHttp
import io.ogwars.cloud.apitest.TestUsers
import io.ogwars.cloud.contracts.events.v1.ConfigChanged
import io.ogwars.cloud.domain.privacy.Person
import io.ogwars.cloud.domain.store.AuditLogStore
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.domain.user.BuiltInRole
import io.ogwars.cloud.messaging.KafkaTopics
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.security.crypto.password.PasswordEncoder
import java.util.UUID

/** What an admin sets for the moderators: templates and texts (D-0364). */
@ApiTest
class ModerationConfigurationTest(
    @LocalServerPort port: Int,
    @Autowired users: WebUserStore,
    @Autowired passwords: PasswordEncoder,
    @Autowired private val audit: AuditLogStore,
    @Value("\${ogcloud.kafka.bootstrap-servers}") kafka: String,
) {
    private val oauth = OAuthHttp(port)
    private val probe = KafkaProbe(kafka)
    private val testUsers = TestUsers(users, passwords)
    private val admin = testUsers.token(testUsers.create(BuiltInRole.ADMIN.id))
    private val moderator = testUsers.token(testUsers.create(BuiltInRole.MODERATOR.id))
    private val name = "Rule ${UUID.randomUUID().toString().take(SUFFIX)}"

    @Test
    fun `templates are made, changed against their version and deleted, and the nodes hear of it`() {
        val steps = listOf(mapOf("durationSeconds" to 3_600), mapOf("durationSeconds" to null))
        val made = oauth.call("POST", TEMPLATES, admin, mapOf("settings" to settings(steps = steps)))
        made.statusCode() shouldBe CREATED
        val id = oauth.json(made)["id"]
        (oauth.json(made)["settings"] as Map<*, *>)["steps"] shouldBe steps
        oauth.jsonList(oauth.call("GET", TEMPLATES, moderator)).map { (it as Map<*, *>)["id"] } shouldContainAll
            listOf(id)

        val change = mapOf("settings" to settings(message = "<red>{reason}"), "version" to 0)
        oauth.call("PUT", "$TEMPLATES/$id", admin, change).statusCode() shouldBe OK
        oauth.call("PUT", "$TEMPLATES/$id", admin, change).statusCode() shouldBe CONFLICT
        oauth.call("DELETE", "$TEMPLATES/$id", admin).statusCode() shouldBe NO_CONTENT
        oauth.call("GET", "$TEMPLATES/$id", moderator).statusCode() shouldBe NOT_FOUND
        oauth.call("DELETE", "$TEMPLATES/$id", admin).statusCode() shouldBe NOT_FOUND

        probe.received(KafkaTopics.CONFIG_CHANGED) {
            ConfigChanged.parseFrom(it).punishmentTemplate.let { t -> t.id == id && t.deleted }
        } shouldBe true
        val entries = audit.about(Person(id.toString())).map { it.metadata }
        entries.map { it["name"] }.count { it == name } shouldBe 2
        entries.single { "steps" in it }["steps"] shouldBe "1h, never ends → 1m"
    }

    @Test
    fun `a template nobody could punish with is refused, and so is a second one of a name`() {
        listOf(
            settings(steps = emptyList()),
            settings(kind = "KICK"),
            settings(message = "<frog>"),
            settings(message = " "),
            settings(name = " "),
            settings(name = "Sp\nam"),
            settings(steps = listOf(mapOf("durationSeconds" to Long.MAX_VALUE))),
        ).forEach { oauth.call("POST", TEMPLATES, admin, mapOf("settings" to it)).statusCode() shouldBe BAD_REQUEST }

        val created = oauth.call("POST", TEMPLATES, admin, mapOf("settings" to settings(name = " $name ")))
        created.statusCode() shouldBe CREATED
        (oauth.json(created)["settings"] as Map<*, *>)["name"] shouldBe name
        val shouted = settings(name = name.uppercase())
        oauth.call("POST", TEMPLATES, admin, mapOf("settings" to shouted)).statusCode() shouldBe CONFLICT
        oauth.call("POST", TEMPLATES, moderator, mapOf("settings" to settings())).statusCode() shouldBe FORBIDDEN
    }

    @Test
    fun `the texts are saved beside the network settings, which keep them`() {
        val before = oauth.json(oauth.call("GET", SETTINGS, admin))
        val texts =
            (before["settings"] as Map<*, *>) +
                mapOf("banMessage" to "<red>Out: {reason}", "mutedCommands" to listOf("shout"))
        val change = mapOf("settings" to texts, "version" to before["version"])

        oauth.call("PUT", SETTINGS, moderator, change).statusCode() shouldBe FORBIDDEN
        oauth.call("PUT", SETTINGS, admin, change).statusCode() shouldBe OK
        oauth.call("PUT", SETTINGS, admin, change).statusCode() shouldBe CONFLICT
        val network = oauth.json(oauth.call("GET", NETWORK, admin))
        oauth.call("PUT", NETWORK, admin, network - "eulaAcceptedAt").statusCode() shouldBe OK

        val after = oauth.json(oauth.call("GET", SETTINGS, moderator))
        after["settings"] shouldBe texts
        val wrong = mapOf("settings" to texts + ("muteMessage" to "<frog>"), "version" to after["version"])
        val refused = oauth.call("PUT", SETTINGS, admin, wrong)
        refused.statusCode() shouldBe BAD_REQUEST
        (oauth.json(refused)["textErrors"] as Map<*, *>).keys shouldBe setOf("muteMessage")
    }

    private fun settings(
        name: String = this.name,
        kind: String = "MUTE",
        message: String? = null,
        steps: List<Map<String, Any?>> = listOf(mapOf("durationSeconds" to 60)),
    ) = mapOf("name" to name, "kind" to kind, "message" to message, "steps" to steps)

    private companion object {
        const val TEMPLATES = "/api/v1/punishment-templates"
        const val SETTINGS = "/api/v1/moderation-settings"
        const val NETWORK = "/api/v1/network"
        const val SUFFIX = 8
        const val OK = 200
        const val CREATED = 201
        const val NO_CONTENT = 204
        const val BAD_REQUEST = 400
        const val FORBIDDEN = 403
        const val NOT_FOUND = 404
        const val CONFLICT = 409
    }
}
