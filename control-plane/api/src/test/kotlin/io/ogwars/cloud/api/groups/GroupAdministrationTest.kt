package io.ogwars.cloud.api.groups

import io.ogwars.cloud.apitest.ApiTest
import io.ogwars.cloud.apitest.KafkaProbe
import io.ogwars.cloud.apitest.OAuthHttp
import io.ogwars.cloud.apitest.TestUsers
import io.ogwars.cloud.contracts.events.v1.ConfigChanged
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.ResourceSpec
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.domain.user.ApiPermission
import io.ogwars.cloud.domain.user.BuiltInRole
import io.ogwars.cloud.messaging.KafkaTopics
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.security.crypto.password.PasswordEncoder
import java.net.http.HttpResponse
import java.util.UUID

@ApiTest
class GroupAdministrationTest(
    @LocalServerPort port: Int,
    @Autowired users: WebUserStore,
    @Autowired passwords: PasswordEncoder,
    @Autowired private val groups: GroupStore,
    @Value("\${ogcloud.kafka.bootstrap-servers}") private val kafka: String,
) {
    private val oauth = OAuthHttp(port)
    private val testUsers = TestUsers(users, passwords)
    private val admin = testUsers.token(testUsers.create(BuiltInRole.ADMIN.id))

    @Test
    fun `a created group is announced to the controller`() {
        val id = groupId()

        oauth.call("POST", GROUPS, admin, create(id)).statusCode() shouldBe CREATED

        oauth.json(oauth.call("GET", "$GROUPS/$id", admin))["id"] shouldBe id
        announced(id) shouldBe true
    }

    @Test
    fun `updates need the version read and keep the type`() {
        val id = groupId()
        val read = version(oauth.call("POST", GROUPS, admin, create(id)))

        val updated = oauth.call("PUT", "$GROUPS/$id", admin, update(version = read, maintenance = true))
        updated.statusCode() shouldBe OK
        oauth.call("PUT", "$GROUPS/$id", admin, update(version = read)).statusCode() shouldBe CONFLICT
        val proxyProfile = update(version = version(updated), profileId = "velocity")
        oauth.call("PUT", "$GROUPS/$id", admin, proxyProfile).statusCode() shouldBe BAD_REQUEST
    }

    @Test
    fun `invalid groups are refused`() {
        oauth.call("POST", GROUPS, admin, create(groupId(), profileId = "paper-0.1")).statusCode() shouldBe BAD_REQUEST
        oauth.call("POST", GROUPS, admin, create(groupId(), type = "PROXY")).statusCode() shouldBe BAD_REQUEST
        oauth.call("POST", GROUPS, admin, create("Not A Label")).statusCode() shouldBe BAD_REQUEST
        // Their pages lead elsewhere, so nobody could open these groups.
        listOf("deleted", "new").forEach {
            oauth.call("POST", GROUPS, admin, create(it)).statusCode() shouldBe BAD_REQUEST
        }
        val foreignImage = create(groupId(), image = "docker.io/evil/paper:latest")
        oauth.call("POST", GROUPS, admin, foreignImage).statusCode() shouldBe BAD_REQUEST
        listOf(
            "jvmFlags" to "-Dfile.encoding='UTF 8'",
            "jvmFlags" to "-Dmojang.sessionserver=https://attacker.example",
            "drainTimeoutSeconds" to 4_294_967_297,
        ).forEach { setting ->
            val group = mapOf("id" to groupId(), "type" to "DYNAMIC", "settings" to settings() + setting)
            oauth.call("POST", GROUPS, admin, group).statusCode() shouldBe BAD_REQUEST
        }
    }

    @Test
    fun `an own image may be pulled only with a secret the operator allows (D-0327)`() {
        val image = "registry.example.com/paper:custom"

        val refused =
            oauth.call(
                "POST",
                GROUPS,
                admin,
                create(groupId(), image = image, pullSecret = "ogcloud-forwarding"),
            )

        refused.statusCode() shouldBe BAD_REQUEST
        refused.body() shouldContain "Pull secret ogcloud-forwarding is not allowed"
        listOf("registry-login", null).forEach { secret ->
            val group = create(groupId(), image = image, pullSecret = secret)
            oauth.call("POST", GROUPS, admin, group).statusCode() shouldBe CREATED
        }
    }

    @Test
    fun `a Paper group needs its platform's minimum memory`() {
        val small = memory("1Gi")
        val refused = oauth.call("POST", GROUPS, admin, small)

        refused.statusCode() shouldBe BAD_REQUEST
        refused.body() shouldContain "at least 1536Mi"
        oauth.call("POST", GROUPS, admin, memory("1536Mi")).statusCode() shouldBe CREATED
        oauth.call("POST", GROUPS, admin, memory("2G")).statusCode() shouldBe CREATED
        oauth.call("POST", GROUPS, admin, memory("lots")).statusCode() shouldBe BAD_REQUEST
    }

    @Test
    fun `a proxy group needs its platform's minimum memory`() {
        val refused = oauth.call("POST", GROUPS, admin, proxy("512Mi"))

        refused.statusCode() shouldBe BAD_REQUEST
        refused.body() shouldContain "at least 768Mi"
        oauth.call("POST", GROUPS, admin, proxy("768Mi")).statusCode() shouldBe CREATED
    }

    private fun proxy(limit: String) =
        mapOf(
            "id" to groupId(),
            "type" to "PROXY",
            "settings" to
                settings(profileId = "velocity") +
                ("resources" to mapOf("memoryRequest" to limit, "memoryLimit" to limit, "cpuRequest" to "500m")),
        )

    // Kubernetes refuses such a pod, so the group could never start a server.
    @Test
    fun `a memory request above the limit is refused`() {
        val refused = oauth.call("POST", GROUPS, admin, memory("2Gi", request = "3Gi"))

        refused.statusCode() shouldBe BAD_REQUEST
        refused.body() shouldContain "memoryRequest"
        oauth.call("POST", GROUPS, admin, memory("2Gi", request = "lots")).statusCode() shouldBe BAD_REQUEST
    }

    // Such a group saved without a word, and its servers never started (D-0301).
    @Test
    fun `CPU and storage that Kubernetes cannot use are refused by name`() {
        mapOf(
            resources("cpuRequest" to "half") to "cpuRequest 'half'",
            resources("cpuLimit" to "2 cores") to "cpuLimit '2 cores'",
            resources("cpuRequest" to "2", "cpuLimit" to "1500m") to "cpuRequest must not exceed cpuLimit",
            create(groupId(), storageSize = "ten") to "storageSize 'ten'",
            create(groupId(), storageSize = "0") to "storageSize",
        ).forEach { (group, problem) ->
            val refused = oauth.call("POST", GROUPS, admin, group)

            refused.statusCode() shouldBe BAD_REQUEST
            refused.body() shouldContain problem
        }

        val saved = resources("cpuRequest" to "0.5", "cpuLimit" to "1500m")
        oauth.call("POST", GROUPS, admin, saved).statusCode() shouldBe CREATED
    }

    private fun memory(
        limit: String,
        request: String = "1Gi",
    ) = resources("memoryRequest" to request, "memoryLimit" to limit)

    /** A new group whose resources differ from the usual ones in [values]. */
    private fun resources(vararg values: Pair<String, String>) =
        mapOf(
            "id" to groupId(),
            "type" to "DYNAMIC",
            "settings" to
                settings() +
                (
                    "resources" to
                        mapOf("memoryRequest" to "1Gi", "memoryLimit" to "2Gi", "cpuRequest" to "500m") + values
                ),
        )

    @Test
    fun `a deleted group can be restored, and its delete job is visible`() {
        val id = groupId()
        oauth.call("POST", GROUPS, admin, create(id))

        val job = oauth.call("DELETE", "$GROUPS/$id", admin)

        job.statusCode() shouldBe ACCEPTED
        oauth.json(job)["kind"] shouldBe "group.delete"
        oauth.call("GET", "$GROUPS/$id", admin).statusCode() shouldBe NOT_FOUND
        deletedIds() shouldContain id
        oauth.jobIds(admin) shouldContain oauth.json(job)["id"]

        oauth.call("POST", "$GROUPS/$id/restore", admin).statusCode() shouldBe OK
        deletedIds() shouldNotContain id
        oauth.call("POST", "$GROUPS/$id/restore", admin).statusCode() shouldBe NOT_FOUND
    }

    @Test
    fun `restarts need maintenance and a positive batch size`() {
        val id = groupId()
        val read = version(oauth.call("POST", GROUPS, admin, create(id)))

        oauth.call("POST", "$GROUPS/$id/restart", admin, mapOf("batchSize" to 2)).statusCode() shouldBe CONFLICT
        oauth.call("PUT", "$GROUPS/$id", admin, update(version = read, maintenance = true)).statusCode() shouldBe OK
        oauth.call("POST", "$GROUPS/$id/restart", admin, mapOf("batchSize" to 0)).statusCode() shouldBe BAD_REQUEST
        val job = oauth.json(oauth.call("POST", "$GROUPS/$id/restart", admin, mapOf("batchSize" to 2)))

        job["payload"] shouldBe mapOf("groupId" to id, "batchSize" to "2")
    }

    // Its limit was fine when it was saved; the full update refuses it since D-0282.
    @Test
    fun `maintenance switches although the group's other settings are no longer allowed`() {
        val id = groupId()
        val resources = ResourceSpec("512Mi", "512Mi", "500m", null)
        groups.create(group(id = id, type = GroupType.PROXY).copy(resources = resources))

        val closed = oauth.call("PUT", "$GROUPS/$id/maintenance", admin, mapOf("enabled" to true))

        closed.statusCode() shouldBe OK
        (oauth.json(closed)["settings"] as Map<*, *>)["maintenance"] shouldBe true
        oauth.call("PUT", "$GROUPS/$id/maintenance", admin, mapOf("enabled" to false)).statusCode() shouldBe OK
        oauth.call("PUT", "$GROUPS/nowhere/maintenance", admin, mapOf("enabled" to true)).statusCode() shouldBe
            NOT_FOUND
    }

    @Test
    fun `viewers read groups and their jobs but change nothing`() {
        val viewer = testUsers.token(testUsers.create(BuiltInRole.VIEWER.id))
        val id = groupId()
        oauth.call("POST", GROUPS, admin, create(id))
        val job = oauth.json(oauth.call("DELETE", "$GROUPS/$id", admin))

        oauth.call("GET", GROUPS, viewer).statusCode() shouldBe OK
        oauth.call("POST", GROUPS, viewer, create(groupId())).statusCode() shouldBe FORBIDDEN
        oauth.call("PUT", "$GROUPS/$id/maintenance", viewer, mapOf("enabled" to true)).statusCode() shouldBe FORBIDDEN
        oauth.jobIds(viewer) shouldContain job["id"]
        val networkOnly = testUsers.token(testUsers.create(BuiltInRole.ADMIN.id), listOf(ApiPermission.NETWORK_READ))
        oauth.jobIds(networkOnly) shouldNotContain job["id"]
    }

    private fun deletedIds() =
        oauth
            .jsonList(
                oauth.call("GET", "$GROUPS/deleted", admin),
            ).map { ((it as Map<*, *>)["group"] as Map<*, *>)["id"] }

    private fun announced(groupId: String): Boolean =
        KafkaProbe(kafka).received(KafkaTopics.CONFIG_CHANGED) { ConfigChanged.parseFrom(it).group.id == groupId }

    private fun version(response: HttpResponse<String>) = (oauth.json(response)["version"] as Number).toLong()

    private fun groupId() = "g-${UUID.randomUUID().toString().take(SUFFIX)}"

    private fun create(
        id: String,
        type: String = "DYNAMIC",
        profileId: String = PAPER,
        image: String? = null,
        pullSecret: String? = null,
        storageSize: String? = null,
    ) = mapOf(
        "id" to id,
        "type" to type,
        "settings" to
            settings(
                profileId = profileId,
                image = image,
                pullSecret = pullSecret,
                storageSize = storageSize,
            ),
    )

    private fun update(
        version: Long,
        maintenance: Boolean = false,
        profileId: String = PAPER,
    ) = mapOf("settings" to settings(maintenance = maintenance, profileId = profileId), "version" to version)

    private fun settings(
        maintenance: Boolean = false,
        profileId: String = PAPER,
        image: String? = null,
        pullSecret: String? = null,
        storageSize: String? = null,
    ) = mapOf(
        "profileId" to profileId,
        "scaling" to
            mapOf(
                "minOnline" to 1,
                "maxInstances" to 5,
                "playersPerServer" to 16,
                "scaleUpThreshold" to 0.8,
                "scaleDownThreshold" to 0.2,
                "cooldownSeconds" to 60,
            ),
        "drainTimeoutSeconds" to 120,
        "maintenance" to maintenance,
        "resources" to
            mapOf("memoryRequest" to "1Gi", "memoryLimit" to "2Gi", "cpuRequest" to "500m", "cpuLimit" to null),
        "jvmFlags" to "",
        "image" to image?.let { mapOf("image" to it, "pullSecretRef" to pullSecret) },
        "storageSize" to storageSize,
    )

    private companion object {
        const val GROUPS = "/api/v1/groups"
        const val PAPER = "paper-26.3"
        const val SUFFIX = 8
        const val OK = 200
        const val CREATED = 201
        const val ACCEPTED = 202
        const val BAD_REQUEST = 400
        const val FORBIDDEN = 403
        const val NOT_FOUND = 404
        const val CONFLICT = 409
    }
}
