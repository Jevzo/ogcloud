package io.ogwars.cloud.api.moderation

import io.ogwars.cloud.apitest.ApiTest
import io.ogwars.cloud.apitest.OAuthHttp
import io.ogwars.cloud.apitest.TestUsers
import io.ogwars.cloud.domain.permission.PlayerRank
import io.ogwars.cloud.domain.privacy.Person
import io.ogwars.cloud.domain.server.T0
import io.ogwars.cloud.domain.store.AuditLogStore
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.domain.user.BuiltInRole
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.security.crypto.password.PasswordEncoder
import java.util.UUID

/** What moderators write about players for each other (D-0363). */
@ApiTest
class PlayerNotesTest(
    @LocalServerPort port: Int,
    @Autowired private val users: WebUserStore,
    @Autowired passwords: PasswordEncoder,
    @Autowired players: PlayerStore,
    @Autowired private val audit: AuditLogStore,
) {
    private val oauth = OAuthHttp(port)
    private val testUsers = TestUsers(users, passwords)
    private val user = testUsers.create(BuiltInRole.MODERATOR.id)
    private val moderator = testUsers.token(user)
    private val player = UUID.randomUUID().also { players.recordSeen(it, "Rita", T0, PlayerRank(it, "default", null)) }

    @Test
    fun `a note is written, read and deleted, and the audit log knows about whom but not what`() {
        val written = write("  Says it was their brother ")
        written.statusCode() shouldBe CREATED
        val note = oauth.json(written)
        note["text"] shouldBe "Says it was their brother"
        note["writtenBy"] shouldBe mapOf("actor" to "user:${user.id}", "name" to user.username)
        listed() shouldContainExactly listOf(note)

        oauth.call("DELETE", "${path(player)}/${note["id"]}", moderator).statusCode() shouldBe NO_CONTENT
        oauth.call("DELETE", "${path(player)}/${note["id"]}", moderator).statusCode() shouldBe NOT_FOUND

        listed().shouldBeEmpty()
        val entries = audit.about(Person(player.toString()))
        entries.map { it.action } shouldContainExactly
            listOf("DELETE /api/v1/players/{uuid}/notes/{id}", "POST /api/v1/players/{uuid}/notes")
        entries.map { it.metadata } shouldContainExactly List(2) { mapOf("id" to note["id"]) }
    }

    @Test
    fun `a note says something about somebody who was here`() {
        write(" ").statusCode() shouldBe BAD_REQUEST
        write("Who?", UUID.randomUUID()).statusCode() shouldBe NOT_FOUND
    }

    @Test
    fun `nobody learns what the team notes about them`() {
        val own = users.find(user.id).shouldNotBeNull()
        write("Watch them")
        val note = listed().single() as Map<*, *>
        users.update(own.revision, own.value.copy(linkedPlayerUuid = player))

        listed().shouldBeEmpty()
        oauth.call("DELETE", "${path(player)}/${note["id"]}", moderator).statusCode() shouldBe NOT_FOUND
        write("I am nice").statusCode() shouldBe FORBIDDEN
        logged(moderator).shouldBeEmpty()

        val colleague = testUsers.token(testUsers.create(BuiltInRole.MODERATOR.id))
        listed(colleague) shouldContainExactly listOf(note)
        logged(colleague).size shouldBe 1

        // However somebody writes the id.
        val shouted = path(player).replace("$player", "$player".uppercase())
        oauth.call("POST", shouted, colleague, mapOf("text" to "Still here")).statusCode() shouldBe CREATED
        listOf(colleague, moderator).map { logged(it).size } shouldContainExactly listOf(2, 0)
    }

    private fun logged(token: String) =
        oauth.json(oauth.call("GET", "/api/v1/logs/audit?targetId=$player", token))["items"] as List<*>

    @Test
    fun `a note is deleted by whoever wrote it, or by those who may configure`() {
        val note = "${path(player)}/${oauth.json(write("Says it was their brother"))["id"]}"
        val (colleague, admin) =
            listOf(BuiltInRole.MODERATOR, BuiltInRole.ADMIN).map { testUsers.token(testUsers.create(it.id)) }

        val refused = oauth.call("DELETE", note, colleague)
        refused.statusCode() shouldBe FORBIDDEN
        oauth.json(refused)["detail"] shouldBe
            "Only whoever wrote or added this can delete it, or holders of moderation:configure"
        oauth.call("DELETE", note, admin).statusCode() shouldBe NO_CONTENT
    }

    @Test
    fun `lines end the same, whatever wrote them`() {
        oauth.json(write("Asked twice\r\nSaid no"))["text"] shouldBe "Asked twice\nSaid no"
    }

    @Test
    fun `whoever was erased is not named again while their token still works`() {
        users.delete(user.id)

        write("Rude").statusCode() shouldBe FORBIDDEN
    }

    @Test
    fun `a viewer reads notes and writes none`() {
        val viewer = testUsers.token(testUsers.create(BuiltInRole.VIEWER.id))

        oauth.call("GET", path(player), viewer).statusCode() shouldBe OK
        write("Hi", token = viewer).statusCode() shouldBe FORBIDDEN
    }

    private fun path(player: UUID) = "/api/v1/players/$player/notes"

    private fun write(
        text: String,
        about: UUID = player,
        token: String = moderator,
    ) = oauth.call("POST", path(about), token, mapOf("text" to text))

    private fun listed(token: String = moderator) = oauth.jsonList(oauth.call("GET", path(player), token))

    private companion object {
        const val OK = 200
        const val CREATED = 201
        const val NO_CONTENT = 204
        const val BAD_REQUEST = 400
        const val FORBIDDEN = 403
        const val NOT_FOUND = 404
    }
}
