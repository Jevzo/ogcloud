package io.ogwars.cloud.api.templates

import io.ogwars.cloud.apitest.ApiTest
import io.ogwars.cloud.apitest.OAuthHttp
import io.ogwars.cloud.apitest.TestUsers
import io.ogwars.cloud.domain.common.IdGenerator
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.job.JobKinds
import io.ogwars.cloud.domain.job.JobState
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.JobStore
import io.ogwars.cloud.domain.store.ObjectStore
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.domain.template.PackKeys
import io.ogwars.cloud.domain.user.ApiPermission
import io.ogwars.cloud.domain.user.BuiltInRole
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.security.crypto.password.PasswordEncoder
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

@ApiTest
class PackImportsTest(
    @LocalServerPort port: Int,
    @Autowired users: WebUserStore,
    @Autowired passwords: PasswordEncoder,
    @Autowired private val groups: GroupStore,
    @Autowired private val objects: ObjectStore,
    @Autowired private val jobs: JobStore,
    @Autowired private val ids: IdGenerator,
) {
    private val oauth = OAuthHttp(port)
    private val testUsers = TestUsers(users, passwords)
    private val admin = testUsers.token(testUsers.create(BuiltInRole.ADMIN.id))

    @Test
    fun `an uploaded pack is staged under the id of the job that imports it`() {
        val groupId = group("fabric-26.3")
        val pack = pack("modrinth.index.json".toByteArray())

        val answer = oauth.upload(imports(groupId), admin, pack, MRPACK)

        answer.statusCode() shouldBe ACCEPTED
        val job = oauth.json(answer)
        job["kind"] shouldBe JobKinds.TEMPLATE_IMPORT
        job["state"] shouldBe "QUEUED"
        job["payload"] shouldBe mapOf("groupId" to groupId, "packFormat" to "mrpack")
        val staged = ByteArrayOutputStream().also { objects.download(PackKeys.of(id(job)), it) }
        staged.toByteArray().toList() shouldBe pack.toList()
        jobs.find(id(job))?.kind shouldBe JobKinds.TEMPLATE_IMPORT
    }

    @Test
    fun `a server pack is staged the same way, under its own format`() {
        val groupId = group("neoforge-26.3")
        val pack = pack()

        val answer = oauth.upload("${imports(groupId)}/server-pack", admin, pack, ZIP)

        answer.statusCode() shouldBe ACCEPTED
        val job = oauth.json(answer)
        job["payload"] shouldBe mapOf("groupId" to groupId, "packFormat" to "server-pack")
        objects.head(PackKeys.of(id(job)))?.sizeBytes shouldBe pack.size.toLong()
        val wrong = oauth.upload("${imports(groupId)}/server-pack", admin, "not a zip".toByteArray(), ZIP)
        wrong.statusCode() shouldBe BAD_REQUEST
        wrong.body() shouldContain "Server packs are .zip files"
        val viewer = testUsers.token(testUsers.create(BuiltInRole.VIEWER.id))
        oauth.upload("${imports(groupId)}/server-pack", viewer, pack, ZIP).statusCode() shouldBe FORBIDDEN
        oauth.upload("${imports(group("paper-26.3"))}/server-pack", admin, pack, ZIP).statusCode() shouldBe BAD_REQUEST
    }

    @Test
    fun `a Modrinth version is named in the job, with nothing staged`() {
        val groupId = group("neoforge-26.3")

        val answer = oauth.call("POST", "${imports(groupId)}/modrinth", admin, mapOf("versionId" to "uim1dISX"))

        answer.statusCode() shouldBe ACCEPTED
        val job = oauth.json(answer)
        job["payload"] shouldBe
            mapOf("groupId" to groupId, "packFormat" to "mrpack", "modrinthVersion" to "uim1dISX")
        objects.head(PackKeys.of(id(job))) shouldBe null
    }

    @Test
    fun `packs go only to groups with a mod loader`() {
        val paper = group("paper-26.3")

        val upload = oauth.upload(imports(paper), admin, pack(), MRPACK)
        val link = oauth.call("POST", "${imports(paper)}/modrinth", admin, mapOf("versionId" to "uim1dISX"))

        upload.statusCode() shouldBe BAD_REQUEST
        upload.body() shouldContain "paper-26.3"
        link.statusCode() shouldBe BAD_REQUEST
        oauth.upload(imports("no-such-group"), admin, pack(), MRPACK).statusCode() shouldBe NOT_FOUND
    }

    @Test
    fun `only zips within the size limit and well-formed version ids are taken`() {
        val groupId = group("fabric-26.3")
        val before = objects.list(PackKeys.PREFIX).size
        val oversized = pack(Random(1).nextBytes(OVERSIZED))

        oauth.upload(imports(groupId), admin, "not a zip".toByteArray(), MRPACK).statusCode() shouldBe BAD_REQUEST
        oauth.upload(imports(groupId), admin, oversized, MRPACK).statusCode() shouldBe CONTENT_TOO_LARGE
        oauth.upload(imports(groupId), admin, oversized, MRPACK, chunked = true).statusCode() shouldBe CONTENT_TOO_LARGE
        oauth
            .call("POST", "${imports(groupId)}/modrinth", admin, mapOf("versionId" to "../project"))
            .statusCode() shouldBe BAD_REQUEST
        objects.list(PackKeys.PREFIX).size shouldBe before
    }

    @Test
    fun `importing needs templates write, following the job templates read`() {
        val groupId = group("fabric-26.3")
        val viewer = testUsers.token(testUsers.create(BuiltInRole.VIEWER.id))
        val reader = testUsers.token(testUsers.create(), listOf(ApiPermission.TEMPLATES_READ))
        val operator = testUsers.token(testUsers.create(), listOf(ApiPermission.NETWORK_READ))

        oauth.upload(imports(groupId), viewer, pack(), MRPACK).statusCode() shouldBe FORBIDDEN
        val job = oauth.json(oauth.upload(imports(groupId), admin, pack(), MRPACK))["id"]

        (job in oauth.jobIds(reader)) shouldBe true
        (job in oauth.jobIds(operator)) shouldBe false
        // Newer jobs of other areas do not push it off the page.
        val rotation = checkNotNull(jobs.find(UUID.fromString(job.toString()))).copy(id = ids.next(), kind = ROTATION)
        jobs.create(rotation.copy(state = JobState.SUCCEEDED))
        val page = oauth.json(oauth.call("GET", "/api/v1/jobs?limit=1", reader))["items"] as List<*>
        (page.single() as Map<*, *>)["id"] shouldBe job
    }

    private fun id(job: Map<*, *>) = UUID.fromString(job["id"].toString())

    private fun group(profileId: String): String {
        val id = "pack-${UUID.randomUUID().toString().take(SUFFIX)}"
        groups.create(group(GroupType.DYNAMIC, id = id, profileId = profileId))
        return id
    }

    private fun imports(groupId: String) = "/api/v1/groups/$groupId/templates/imports"

    private fun pack(content: ByteArray = byteArrayOf(1)): ByteArray =
        ByteArrayOutputStream()
            .also { out ->
                ZipOutputStream(out).use {
                    it.putNextEntry(ZipEntry("overrides/config.txt"))
                    it.write(content)
                }
            }.toByteArray()

    private companion object {
        const val MRPACK = "application/x-modrinth-modpack+zip"
        const val ZIP = "application/zip"
        const val ROTATION = JobKinds.FORWARDING_ROTATE
        const val SUFFIX = 8

        /** Random bytes barely compress, so the pack stays above the test limit of 1 MB. */
        const val OVERSIZED = 2 * 1024 * 1024
        const val OK = 200
        const val ACCEPTED = 202
        const val BAD_REQUEST = 400
        const val FORBIDDEN = 403
        const val NOT_FOUND = 404
        const val CONTENT_TOO_LARGE = 413
    }
}
