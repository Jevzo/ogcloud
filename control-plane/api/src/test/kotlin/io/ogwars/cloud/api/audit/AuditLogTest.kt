package io.ogwars.cloud.api.audit

import io.ogwars.cloud.api.auth.FirstPartyClients
import io.ogwars.cloud.apitest.ApiTest
import io.ogwars.cloud.apitest.OAuthHttp
import io.ogwars.cloud.apitest.TEST_ISSUER
import io.ogwars.cloud.apitest.TestAuthenticators
import io.ogwars.cloud.apitest.TestPasskeys
import io.ogwars.cloud.apitest.TestUsers
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.permission.PlayerRank
import io.ogwars.cloud.domain.session.PlayerSession
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.SessionStore
import io.ogwars.cloud.domain.store.TemplateVersionStore
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.domain.template.TemplateSource
import io.ogwars.cloud.domain.template.TemplateVersion
import io.ogwars.cloud.domain.user.BuiltInRole
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.web.webauthn.management.PublicKeyCredentialUserEntityRepository
import org.springframework.security.web.webauthn.management.UserCredentialRepository
import java.time.Instant
import java.util.UUID

/** The audit log says who created, changed or ran what (D-0330), and who signed in (D-0329). */
@ApiTest
class AuditLogTest(
    @LocalServerPort port: Int,
    @Autowired private val users: WebUserStore,
    @Autowired passwords: PasswordEncoder,
    @Autowired private val groups: GroupStore,
    @Autowired private val templates: TemplateVersionStore,
    @Autowired private val players: PlayerStore,
    @Autowired private val sessions: SessionStore,
    @Autowired private val trail: AuditTrail,
    @Autowired entities: PublicKeyCredentialUserEntityRepository,
    @Autowired credentials: UserCredentialRepository,
) {
    private val oauth = OAuthHttp(port)
    private val testUsers = TestUsers(users, passwords)
    private val authenticators = TestAuthenticators(oauth, testUsers)
    private val passkeys = TestPasskeys(entities, credentials)
    private val owner = testUsers.token(testUsers.create(BuiltInRole.OWNER.id))

    @Test
    fun `what was created is the target`() {
        val suffix = suffix()
        val group = existingGroup()
        val settings = oauth.json(oauth.call("GET", "$API/groups/$group", owner))["settings"]
        val role = mapOf("id" to "role-$suffix", "name" to "Role", "permissions" to listOf("servers:read"))
        val client = mapOf("name" to "Bot", "scopes" to listOf("servers:read", "groups:read"))
        val user =
            mapOf(
                "username" to "user-$suffix",
                "email" to "$suffix@example.com",
                "password" to TestUsers.PASSWORD,
                "roleId" to "viewer",
            )

        create("groups", mapOf("id" to "g-$suffix", "type" to "DYNAMIC", "settings" to settings))
        create("roles", role)
        val userId = create("users", user)["id"]
        val clientId = create("oauth-clients", client)["clientId"]

        entry("groups", "g-$suffix")["action"] shouldBe "POST /api/v1/groups"
        entry("roles", "role-$suffix")["metadata"] shouldBe mapOf("permissions" to "servers:read")
        entry("users", userId)["metadata"] shouldBe mapOf("roleId" to "viewer")
        entry("oauth-clients", clientId)["metadata"] shouldBe mapOf("scopes" to "groups:read, servers:read")
    }

    @Test
    fun `a change names its fields, without anybody's name or email`() {
        val user = testUsers.create("viewer")
        val changed =
            mapOf(
                "username" to user.username,
                "email" to "new-${user.email}",
                "roleId" to "admin",
                "enabled" to true,
                "version" to 0,
            )
        oauth.call("PUT", "$API/users/${user.id}", owner, changed).statusCode() shouldBe OK

        entry("users", user.id)["metadata"] shouldBe mapOf("email" to "changed", "roleId" to "viewer → admin")
    }

    @Test
    fun `a template's entries belong to its group`() {
        val group = existingGroup()
        val version = UUID.randomUUID()
        val key = "templates/$group/$version.tar.gz"
        val creator = Actor.system("test")
        templates.add(
            TemplateVersion(
                version,
                group(id = group).id,
                key,
                "a".repeat(SHA),
                1,
                TemplateSource.UPLOAD,
                creator,
                Instant.now(),
            ),
        )

        oauth.call("DELETE", "$API/groups/$group/templates/$version", owner).statusCode() shouldBe NO_CONTENT

        entry("groups", group)["metadata"] shouldBe mapOf("versionId" to version.toString())
    }

    @Test
    fun `commands and moves say what they did`() {
        val group = existingGroup()
        val player = UUID.randomUUID()
        players.recordSeen(player, "Mover", Instant.now(), PlayerRank(player, "default", null))
        sessions.put(PlayerSession(player, "Mover", UUID.randomUUID(), null, "default", 0, Instant.now()))
        val command = mapOf("target" to "GROUP", "id" to group, "command" to "op Stranger")

        oauth.call("POST", "$API/commands", owner, command).statusCode() shouldBe ACCEPTED
        oauth.call("POST", "$API/players/$player/transfer", owner, mapOf("groupId" to group)).statusCode() shouldBe
            ACCEPTED

        entry("groups", group)["metadata"] shouldBe mapOf("command" to "op Stranger")
        entry("players", player)["metadata"] shouldBe mapOf("groupId" to group)
    }

    @Test
    fun `a command is audited as it was sent, and none goes past the log`() {
        val group = existingGroup()

        fun run(line: String) =
            oauth
                .call("POST", "$API/commands", owner, mapOf("target" to "GROUP", "id" to group, "command" to line))
                .statusCode()

        run(" ".repeat(AuditTrail.MAX_DETAIL) + "/op Stranger") shouldBe ACCEPTED
        entry("groups", group)["metadata"] shouldBe mapOf("command" to "op Stranger")

        run("op Stranger\u0000") shouldBe BAD_REQUEST
        run("say " + "a".repeat(AuditTrail.MAX_DETAIL)) shouldBe BAD_REQUEST
        entries("groups", group).size shouldBe 1
    }

    @Test
    fun `what the database cannot store does not cost the entry`() {
        val target = UUID.randomUUID()
        val cutInTwo = "a".repeat(AuditTrail.MAX_DETAIL - 1) + "\uD83D\uDE00"

        trail.record(Actor.system("test"), "POST /test", "tests", "$target", mapOf("a" to "x\u0000y", "b" to cutInTwo))

        entry("tests", target)["metadata"] shouldBe
            mapOf("a" to "x\uFFFDy", "b" to "a".repeat(AuditTrail.MAX_DETAIL - 1) + "?\u2026")
    }

    @Test
    fun `a sign-in counts once per login, and new second factors are named`() {
        val user = testUsers.create("viewer")
        val verifier = "verifier-${UUID.randomUUID()}-${UUID.randomUUID()}"
        val callback = oauth.authorize(FirstPartyClients.WEB, REDIRECT, user.username, TestUsers.PASSWORD, verifier)
        val login = oauth.exchange(FirstPartyClients.WEB, oauth.codeFrom(callback), REDIRECT, verifier)
        oauth.refresh(FirstPartyClients.WEB, login.refreshToken.shouldNotBeNull()).statusCode() shouldBe OK
        passkeys.register(user.id)

        entries("users", user.id).map { it["action"] to it["metadata"] } shouldContainExactlyInAnyOrder
            listOf(
                "account.signed-in" to mapOf("clientId" to FirstPartyClients.WEB),
                "account.passkey-added" to mapOf("passkeyId" to passkeyId(user.id)),
            )
        oauth.json(oauth.call("GET", "$API/users/${user.id}", owner))["lastLoginAt"].shouldNotBeNull()
        oauth.json(oauth.call("GET", "$API/users/${testUsers.create().id}", owner))["lastLoginAt"] shouldBe null
    }

    private fun passkeyId(user: UUID): String {
        val export = oauth.json(oauth.call("GET", "$API/privacy/users/$user", owner))
        return ((export["passkeys"] as List<*>).single() as Map<*, *>)["id"] as String
    }

    private fun create(
        kind: String,
        body: Map<String, Any?>,
    ): Map<*, *> {
        val created = oauth.call("POST", "$API/$kind", owner, body)
        created.statusCode() shouldBe CREATED
        return oauth.json(created)
    }

    private fun entries(
        type: String,
        id: Any?,
    ): List<Map<*, *>> =
        (oauth.json(oauth.call("GET", "$API/logs/audit?targetType=$type&targetId=$id", owner))["items"] as List<*>)
            .map { it as Map<*, *> }

    private fun entry(
        type: String,
        id: Any?,
    ) = entries(type, id).single()

    private fun existingGroup(): String = "audit-${suffix()}".also { groups.create(group(id = it)) }

    private fun suffix() = UUID.randomUUID().toString().take(SUFFIX)

    private companion object {
        const val API = "/api/v1"
        const val REDIRECT = "$TEST_ISSUER/auth/callback"
        const val SUFFIX = 8
        const val SHA = 64
        const val OK = 200
        const val CREATED = 201
        const val ACCEPTED = 202
        const val BAD_REQUEST = 400
        const val NO_CONTENT = 204
    }
}
