package io.ogwars.cloud.api.network

import io.ogwars.cloud.apitest.ApiTest
import io.ogwars.cloud.apitest.OAuthHttp
import io.ogwars.cloud.apitest.TestUsers
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.network.serverIcon
import io.ogwars.cloud.domain.store.ConflictException
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.domain.user.ApiPermission
import io.ogwars.cloud.domain.user.BuiltInRole
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.security.crypto.password.PasswordEncoder
import java.util.UUID

@ApiTest
class NetworkAdministrationTest(
    @LocalServerPort port: Int,
    @Autowired users: WebUserStore,
    @Autowired passwords: PasswordEncoder,
    @Autowired private val groups: GroupStore,
) {
    private val oauth = OAuthHttp(port)
    private val testUsers = TestUsers(users, passwords)
    private val admin = testUsers.token(testUsers.create(BuiltInRole.ADMIN.id))
    private val owner = testUsers.token(testUsers.create(BuiltInRole.OWNER.id))

    // The seeded settings name "lobby" as the default group, and updates check that it exists.
    @BeforeEach
    fun defaultGroup() {
        try {
            groups.create(group(id = "lobby"))
        } catch (_: ConflictException) {
            // Another test created it already.
        }
    }

    @Test
    fun `settings change against their version and keep the EULA acceptance`() {
        val motd = "<green>Welcome ${System.nanoTime()}"
        val changed = update(mapOf("motd" to motd))

        oauth.call("PUT", NETWORK, admin, changed).statusCode() shouldBe OK
        oauth.call("PUT", NETWORK, admin, changed).statusCode() shouldBe CONFLICT
        fields()["motd"] shouldBe motd
    }

    @Test
    fun `a network save keeps the Minecraft link requirement, which is no network setting (D-0229)`() {
        val required = mapOf("requireMinecraftLink" to true)
        oauth.call("PUT", SIGN_IN_RULES, admin, required).statusCode() shouldBe FORBIDDEN
        oauth.call("PUT", SIGN_IN_RULES, owner, required).statusCode() shouldBe OK
        try {
            oauth.call("PUT", NETWORK, admin, update(mapOf("motd" to "<gray>Kept"))).statusCode() shouldBe OK

            oauth.json(oauth.call("GET", SIGN_IN_RULES, owner))["requireMinecraftLink"] shouldBe true
            fields().containsKey("requireMinecraftLink") shouldBe false
        } finally {
            oauth.call("PUT", SIGN_IN_RULES, owner, mapOf("requireMinecraftLink" to false))
        }
    }

    @Test
    fun `texts are refused unless they are valid tag texts with their own placeholders (D-0205)`() {
        val refused = oauth.call("PUT", NETWORK, admin, update(mapOf("tablistHeader" to "{players} online")))

        refused.statusCode() shouldBe BAD_REQUEST
        val problem = oauth.json(refused)
        problem["detail"] shouldBe
            "tablistHeader: {players} is no placeholder here; this text offers {server}, {group}, {proxy}, " +
            "{onlinePlayers}, {maxPlayers}, {ping}, {permissionGroup} (at character 0)"
        (problem["textErrors"] as Map<*, *>)["tablistHeader"] shouldBe
            listOf(
                mapOf(
                    "code" to "UNKNOWN_PLACEHOLDER",
                    "offset" to 0,
                    "length" to 9,
                    "reason" to
                        "{players} is no placeholder here; this text offers {server}, {group}, {proxy}, " +
                        "{onlinePlayers}, {maxPlayers}, {ping}, {permissionGroup}",
                ),
            )
    }

    @Test
    fun `the server icon is saved with the settings and goes with a null (D-0291)`() {
        val icon = serverIcon()

        oauth.call("PUT", NETWORK, admin, update(mapOf("serverIcon" to icon))).statusCode() shouldBe OK
        oauth.call("PUT", NETWORK, admin, update(mapOf("motd" to "<gray>Same icon"))).statusCode() shouldBe OK
        fields()["serverIcon"] shouldBe icon

        oauth.call("PUT", NETWORK, admin, update(mapOf("serverIcon" to null))).statusCode() shouldBe OK
        fields()["serverIcon"] shouldBe null
    }

    @Test
    fun `a picture Minecraft cannot show is refused as the server icon`() {
        val refused = oauth.call("PUT", NETWORK, admin, update(mapOf("serverIcon" to serverIcon(width = 32))))

        refused.statusCode() shouldBe BAD_REQUEST
        oauth.json(refused)["detail"] shouldBe "serverIcon: must be 64 × 64 pixels, not 32 × 64"
        fields()["serverIcon"] shouldBe null
    }

    @Test
    fun `the default group must exist and run game servers`() {
        val proxies = "default-${UUID.randomUUID().toString().take(SUFFIX)}"
        groups.create(group(GroupType.PROXY, id = proxies))

        listOf("nowhere", proxies).forEach {
            oauth.call("PUT", NETWORK, admin, update(mapOf("defaultGroupId" to it))).statusCode() shouldBe BAD_REQUEST
        }
    }

    @Test
    fun `only owners accept the EULA, once`() {
        val owner = testUsers.token(testUsers.create(BuiltInRole.OWNER.id))

        oauth.call("POST", "$NETWORK/eula", admin).statusCode() shouldBe FORBIDDEN
        val accepted = oauth.json(oauth.call("POST", "$NETWORK/eula", owner))["eulaAcceptedAt"].shouldNotBeNull()
        oauth.json(oauth.call("POST", "$NETWORK/eula", owner))["eulaAcceptedAt"] shouldBe accepted
    }

    @Test
    fun `a network restart needs maintenance, a rotation does not`() {
        oauth.call("POST", "$NETWORK/restart", admin, mapOf("batchSize" to null)).statusCode() shouldBe CONFLICT

        val rotation = oauth.call("POST", "$NETWORK/forwarding/rotate", admin)
        rotation.statusCode() shouldBe ACCEPTED
        oauth.json(rotation)["kind"] shouldBe "forwarding.rotate"

        maintenance(true) shouldBe true
        try {
            oauth.json(oauth.call("POST", "$NETWORK/restart", admin, mapOf("batchSize" to null)))["kind"] shouldBe
                "network.restart"
        } finally {
            maintenance(false) shouldBe false
        }
    }

    @Test
    fun `reading needs network read`() {
        val moderator = testUsers.token(testUsers.create(BuiltInRole.MODERATOR.id))
        val reader = testUsers.token(testUsers.create(), listOf(ApiPermission.NETWORK_READ))

        oauth.call("GET", NETWORK, moderator).statusCode() shouldBe FORBIDDEN
        oauth.call("GET", NETWORK, reader).statusCode() shouldBe OK
    }

    /** Switches only network maintenance and answers what the settings then say. */
    private fun maintenance(enabled: Boolean): Any? {
        val switched = oauth.call("PUT", "$NETWORK/maintenance", admin, mapOf("enabled" to enabled))
        switched.statusCode() shouldBe OK
        return (oauth.json(switched)["settings"] as Map<*, *>)["maintenance"]
    }

    private fun fields(): Map<*, *> = oauth.json(oauth.call("GET", NETWORK, admin))["settings"] as Map<*, *>

    /** The current settings with [changes], against the current version. */
    private fun update(changes: Map<String, Any?>): Map<String, Any?> {
        val current = oauth.json(oauth.call("GET", NETWORK, admin))
        return mapOf("settings" to (current["settings"] as Map<*, *>) + changes, "version" to current["version"])
    }

    private companion object {
        const val SUFFIX = 8
        const val NETWORK = "/api/v1/network"
        const val SIGN_IN_RULES = "/api/v1/users/sign-in-rules"
        const val OK = 200
        const val ACCEPTED = 202
        const val BAD_REQUEST = 400
        const val FORBIDDEN = 403
        const val CONFLICT = 409
    }
}
