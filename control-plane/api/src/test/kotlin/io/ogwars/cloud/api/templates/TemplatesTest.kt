package io.ogwars.cloud.api.templates

import io.ogwars.cloud.apitest.ApiTest
import io.ogwars.cloud.apitest.OAuthHttp
import io.ogwars.cloud.apitest.TestUsers
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.ObjectStore
import io.ogwars.cloud.domain.store.TemplateVersionStore
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.domain.template.TemplateKeys
import io.ogwars.cloud.domain.template.TemplateSource
import io.ogwars.cloud.domain.template.TemplateVersion
import io.ogwars.cloud.domain.user.ApiPermission
import io.ogwars.cloud.domain.user.BuiltInRole
import io.ogwars.cloud.storage.SavedInParts
import io.ogwars.cloud.storage.saveInParts
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.security.crypto.password.PasswordEncoder
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.util.HexFormat
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.random.Random

@ApiTest
class TemplatesTest(
    @LocalServerPort port: Int,
    @Autowired users: WebUserStore,
    @Autowired passwords: PasswordEncoder,
    @Autowired private val groups: GroupStore,
    @Autowired private val objects: ObjectStore,
    @Autowired private val versions: TemplateVersionStore,
) {
    private val oauth = OAuthHttp(port)
    private val testUsers = TestUsers(users, passwords)
    private val admin = testUsers.token(testUsers.create(BuiltInRole.ADMIN.id))

    @Test
    fun `an upload becomes a version that round-trips and is promoted on request`() {
        val groupId = group(GroupType.DYNAMIC)
        val archive = archive("lobby world")

        val uploaded = oauth.upload(templates(groupId), admin, archive, GZIP)

        uploaded.statusCode() shouldBe CREATED
        val version = oauth.json(uploaded)
        version["active"] shouldBe false
        version["sha256"] shouldBe HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(archive))
        oauth.download("${templates(groupId)}/${version["id"]}/content", admin).body().toList() shouldBe
            archive.toList()

        val promoted = oauth.call("PUT", "${templates(groupId)}/active", admin, mapOf("versionId" to version["id"]))
        oauth.json(promoted)["active"] shouldBe true
        groups
            .find(GroupId(groupId))
            ?.value
            ?.activeTemplateVersionId
            .toString() shouldBe version["id"]
    }

    @Test
    fun `a STATIC group starts from every new version`() {
        val groupId = group(GroupType.STATIC)

        oauth.json(oauth.upload(templates(groupId), admin, archive("smp world"), GZIP))["active"] shouldBe true
    }

    @Test
    fun `only gzip archives within the size limit are taken`() {
        val groupId = group(GroupType.DYNAMIC)

        oauth.upload(templates(groupId), admin, "not an archive".toByteArray(), GZIP).statusCode() shouldBe BAD_REQUEST
        // A STATIC group would wipe its volume for it and never start again.
        listOf("dump.sql", "x".repeat(TAR_BLOCK)).forEach {
            oauth.upload(templates(groupId), admin, gzip(it.toByteArray()), GZIP).statusCode() shouldBe BAD_REQUEST
        }
        oauth.upload(templates(groupId), admin, ByteArray(0), GZIP).statusCode() shouldBe BAD_REQUEST
        oauth.upload(templates(groupId), admin, archive(Random(1).nextBytes(OVERSIZED)), GZIP).statusCode() shouldBe
            CONTENT_TOO_LARGE
        // Without a Content-Length only the counting stream can tell, and the partial upload must not stay behind.
        oauth
            .upload(
                templates(groupId),
                admin,
                archive(Random(2).nextBytes(OVERSIZED)),
                GZIP,
                chunked = true,
            ).statusCode() shouldBe
            CONTENT_TOO_LARGE
        oauth.jsonList(oauth.call("GET", templates(groupId), admin)) shouldBe emptyList<Any>()
        objects.list("${TemplateKeys.PREFIX}$groupId/") shouldBe emptyList()
    }

    @Test
    fun `the active version stays, others can be deleted`() {
        val groupId = group(GroupType.DYNAMIC)
        val first = oauth.json(oauth.upload(templates(groupId), admin, archive("first"), GZIP))["id"]
        val second = oauth.json(oauth.upload(templates(groupId), admin, archive("second"), GZIP))["id"]
        oauth.call("PUT", "${templates(groupId)}/active", admin, mapOf("versionId" to second))

        oauth.call("DELETE", "${templates(groupId)}/$second", admin).statusCode() shouldBe CONFLICT
        oauth.call("DELETE", "${templates(groupId)}/$first", admin).statusCode() shouldBe NO_CONTENT
        oauth.download("${templates(groupId)}/$first/content", admin).statusCode() shouldBe NOT_FOUND
        oauth
            .call(
                "PUT",
                "${templates(group(GroupType.DYNAMIC))}/active",
                admin,
                mapOf("versionId" to second),
            ).statusCode() shouldBe
            NOT_FOUND
    }

    // The browser saves the file by itself, so a world of gigabytes is never held in the page (D-0331).
    @Test
    fun `a ticket downloads its version once, without a token`() {
        val groupId = group(GroupType.DYNAMIC)
        val archive = archive("lobby world")
        val version = oauth.json(oauth.upload(templates(groupId), admin, archive, GZIP))["id"]
        val viewer = testUsers.token(testUsers.create(BuiltInRole.VIEWER.id))
        val tickets = "${templates(groupId)}/$version/download-ticket"

        val ticket = oauth.json(oauth.call("POST", tickets, viewer))["ticket"]
        val download = oauth.download("$DOWNLOADS?ticket=$ticket", token = null)

        download.statusCode() shouldBe OK
        download.body().toList() shouldBe archive.toList()
        download.headers().firstValue("Content-Length").orElse("") shouldBe archive.size.toString()
        download.headers().firstValue("Content-Disposition").orElse("") shouldBe
            "attachment; filename=\"$groupId-$version.tar.gz\""
        oauth.download("$DOWNLOADS?ticket=$ticket", token = null).statusCode() shouldBe UNAUTHORIZED
        val withoutTemplates = testUsers.token(testUsers.create(), listOf(ApiPermission.OVERVIEW_READ))
        oauth.call("POST", tickets, withoutTemplates).statusCode() shouldBe FORBIDDEN
    }

    @Test
    fun `what a server saved in parts downloads as an archive of its files (D-0323)`() {
        val groupId = GroupId(group(GroupType.STATIC))
        val files = mapOf("server.properties" to "motd=Hi", "world/level.dat" to "a level")
        val save = objects.saveInParts(groupId, files, emptyDirectories = listOf("plugins"), background = true)
        val size = files.values.sumOf { it.length }.toLong()
        val id = version(groupId, save, size)

        val listed = oauth.jsonList(oauth.call("GET", templates(groupId.value), admin)).single() as Map<*, *>
        val download = oauth.download("${templates(groupId.value)}/$id/content", admin)

        listed["source"] shouldBe "BACKGROUND"
        listed["sizeBytes"] shouldBe size
        unpacked(download.body()) shouldBe files + ("plugins/" to "")
    }

    // The browser saves whatever comes to its end, so half an archive must not look like a whole one.
    @Test
    fun `a save whose part is gone breaks its download off`() {
        val groupId = GroupId(group(GroupType.STATIC))
        val world = Random(1).nextBytes(WORLD_BYTES).toHexString()
        val save = objects.saveInParts(groupId, mapOf("world" to world), partBytes = PART_BYTES)
        objects.delete(save.parts.last())
        val id = version(groupId, save, world.length.toLong())

        shouldThrow<IOException> { oauth.download("${templates(groupId.value)}/$id/content", admin) }
    }

    @Test
    fun `a save that cannot even be started is an answer, not a file`() {
        val groupId = GroupId(group(GroupType.STATIC))
        val (withoutPart, unreadable) = List(2) { objects.saveInParts(groupId, mapOf("world" to "level $it")) }
        withoutPart.parts.forEach(objects::delete)
        objects.upload(unreadable.objectKey, "no list".byteInputStream())

        listOf(withoutPart, unreadable).forEach {
            val id = version(groupId, it, 1)
            val answer = oauth.download("${templates(groupId.value)}/$id/content", admin)

            answer.statusCode() shouldBe INTERNAL_SERVER_ERROR
            answer.headers().firstValue("Content-Type").orElse("") shouldBe "application/problem+json"
            answer.headers().firstValue("Content-Disposition").isPresent shouldBe false
        }
    }

    private fun version(
        groupId: GroupId,
        save: SavedInParts,
        sizeBytes: Long,
    ): UUID {
        val id = UUID.randomUUID()
        val agent = Actor.system("template-agent")
        val source = TemplateSource.BACKGROUND
        versions.add(
            TemplateVersion(id, groupId, save.objectKey, save.sha256, sizeBytes, source, agent, Instant.now()),
        )
        return id
    }

    private fun unpacked(archive: ByteArray): Map<String, String> =
        TarArchiveInputStream(GZIPInputStream(archive.inputStream())).use { tar ->
            generateSequence { tar.nextEntry }.associate { it.name to tar.readAllBytes().decodeToString() }
        }

    @Test
    fun `viewers download but do not upload`() {
        val viewer = testUsers.token(testUsers.create(BuiltInRole.VIEWER.id))
        val groupId = group(GroupType.DYNAMIC)

        oauth.call("GET", templates(groupId), viewer).statusCode() shouldBe OK
        oauth.upload(templates(groupId), viewer, archive("x"), GZIP).statusCode() shouldBe FORBIDDEN
    }

    private fun group(type: GroupType): String {
        val id = "tpl-${UUID.randomUUID().toString().take(SUFFIX)}"
        groups.create(group(type, id = id))
        return id
    }

    private fun templates(groupId: String) = "/api/v1/groups/$groupId/templates"

    private fun archive(content: String) = archive(content.toByteArray())

    /** Gzipped bytes that start as a tar does, with its mark in the first header. */
    private fun archive(content: ByteArray): ByteArray {
        val header = ByteArray(TAR_BLOCK)
        "ustar".toByteArray().copyInto(header, TAR_MARK_AT)
        return gzip(header + content)
    }

    private fun gzip(content: ByteArray): ByteArray =
        ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(content) } }.toByteArray()

    private companion object {
        const val GZIP = "application/gzip"
        const val SUFFIX = 8
        const val TAR_BLOCK = 512
        const val TAR_MARK_AT = 257
        const val DOWNLOADS = "/api/v1/template-downloads"

        /** Random bytes barely compress, so the archive stays above the test limit of 1 MB. */
        const val OVERSIZED = 2 * 1024 * 1024
        const val OK = 200
        const val CREATED = 201
        const val NO_CONTENT = 204
        const val BAD_REQUEST = 400
        const val UNAUTHORIZED = 401
        const val FORBIDDEN = 403
        const val NOT_FOUND = 404
        const val CONFLICT = 409
        const val CONTENT_TOO_LARGE = 413
        const val INTERNAL_SERVER_ERROR = 500

        /** Well above what the server keeps back before it answers. */
        const val WORLD_BYTES = 256 * 1024
        const val PART_BYTES = 64 * 1024
    }
}
