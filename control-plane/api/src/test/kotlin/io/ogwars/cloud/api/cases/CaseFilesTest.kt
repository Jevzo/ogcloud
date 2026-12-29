package io.ogwars.cloud.api.cases

import io.ogwars.cloud.api.privacy.Privacy
import io.ogwars.cloud.apitest.ApiTest
import io.ogwars.cloud.apitest.OAuthHttp
import io.ogwars.cloud.apitest.TestPlayers
import io.ogwars.cloud.apitest.TestUsers
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.moderation.CaseFile
import io.ogwars.cloud.domain.privacy.Person
import io.ogwars.cloud.domain.store.AuditLogStore
import io.ogwars.cloud.domain.store.CaseStore
import io.ogwars.cloud.domain.store.NewReport
import io.ogwars.cloud.domain.store.ObjectStore
import io.ogwars.cloud.domain.store.PermissionGroupStore
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.SessionStore
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.domain.user.BuiltInRole
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.http.MediaType
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.TestPropertySource
import java.net.URLEncoder
import java.net.http.HttpResponse
import java.time.Instant
import java.util.UUID

@ApiTest
@TestPropertySource(properties = ["ogcloud.case-files.max-size=1KB", "ogcloud.case-files.max-per-case=2"])
class CaseFilesTest(
    @LocalServerPort port: Int,
    @Autowired private val users: WebUserStore,
    @Autowired passwords: PasswordEncoder,
    @Autowired players: PlayerStore,
    @Autowired sessions: SessionStore,
    @Autowired ranks: PermissionGroupStore,
    @Autowired private val cases: CaseStore,
    @Autowired private val objects: ObjectStore,
    @Autowired private val audit: AuditLogStore,
    @Autowired private val privacy: Privacy,
) {
    private val oauth = OAuthHttp(port)
    private val testUsers = TestUsers(users, passwords)
    private val people = TestPlayers(players, ranks, sessions)
    private val moderator = testUsers.token(testUsers.create(BuiltInRole.MODERATOR.id))
    private val reported = people.create()
    private val case =
        cases
            .report(
                UUID.randomUUID(),
                reported.uuid,
                NewReport(UUID.randomUUID(), people.create().uuid, "Cheating", Instant.EPOCH, null),
            ).id
    private val files = "$CASES_PATH/$case/files"

    @Test
    fun `a picture stays with its case, and whoever sees the case sees it`() {
        val added = add("Fly hack ü.png", PICTURE)

        added.statusCode() shouldBe CREATED
        val file = oauth.json(added)
        file["type"] shouldBe "PNG"
        file["sizeBytes"] shouldBe PICTURE.size
        val details = oauth.json(oauth.call("GET", "$CASES_PATH/$case", moderator))
        file["name"] shouldBe "Fly hack ü.png"
        details["files"] shouldBe listOf(file)
        details["fileLimits"] shouldBe mapOf("maxSizeBytes" to 1024, "maxFiles" to 2)
        audit.about(Person(case.toString())).map { it.action to it.metadata } shouldContainExactly
            listOf("POST $CASES_PATH/{id}/files" to mapOf("file" to file["id"]))

        val viewer = testUsers.token(testUsers.create(BuiltInRole.VIEWER.id))
        val ticket = ticket(viewer)
        repeat(2) {
            val seen = look(file, ticket)
            seen.statusCode() shouldBe OK
            seen.body().toList() shouldBe PICTURE.toList()
            seen.header("Content-Type") shouldBe "image/png"
            seen.header("X-Content-Type-Options") shouldBe "nosniff"
            seen.header("Content-Security-Policy") shouldBe "default-src 'none'; sandbox"
            seen.header("Cache-Control") shouldContain "no-store"
        }
        look(file, "guessed").statusCode() shouldBe UNAUTHORIZED
        look(mapOf("id" to UUID.randomUUID()), ticket).statusCode() shouldBe NOT_FOUND
        oauth.upload("$files?name=x.png", viewer, PICTURE, BINARY).statusCode() shouldBe FORBIDDEN
    }

    @Test
    fun `a ticket opens no other case's files`() {
        val file = oauth.json(add("a.png", PICTURE))
        val other = people.create()
        val report = NewReport(UUID.randomUUID(), reported.uuid, "Spam", Instant.EPOCH, null)
        val another = cases.report(UUID.randomUUID(), other.uuid, report).id

        look(file, ticket(of = another)).statusCode() shouldBe NOT_FOUND
    }

    @Test
    fun `players of videos get the part they ask for`() {
        val file = oauth.json(add("jump.mp4", VIDEO))
        val ticket = ticket()
        val last = VIDEO.size - 1

        mapOf("bytes=0-" to 0..last, "bytes=10-19" to 10..19, "bytes=-5" to last - 4..last, "bytes=90-9999" to 90..last)
            .forEach { (asked, part) ->
                val answer = look(file, ticket, asked)
                answer.statusCode() shouldBe PARTIAL
                answer.header("Content-Type") shouldBe "video/mp4"
                answer.header("Content-Range") shouldBe "bytes ${part.first}-${part.last}/${VIDEO.size}"
                answer.body().toList() shouldBe VIDEO.slice(part)
            }
        listOf("bytes=${VIDEO.size}-", "bytes=9-3", "lines=1-2").forEach {
            val refused = look(file, ticket, it)
            refused.statusCode() shouldBe NOT_SATISFIABLE
            refused.header("Content-Range") shouldBe "bytes */${VIDEO.size}"
        }
    }

    @Test
    fun `other files, large ones and too many are refused, and nothing of them stays`() {
        val refused = add("innocent.png", "<svg onload=alert(1)>".toByteArray())
        refused.statusCode() shouldBe BAD_REQUEST
        oauth.json(refused)["detail"] shouldBe
            "Only pictures (PNG, JPEG, WebP) and videos (MP4, WebM) can be added"
        add("%20", PICTURE, encoded = true).statusCode() shouldBe BAD_REQUEST
        val large = PICTURE + ByteArray(1024)
        add("a.png", large).statusCode() shouldBe TOO_LARGE
        oauth.upload("$files?name=a.png", moderator, large, BINARY, chunked = true).statusCode() shouldBe TOO_LARGE
        stored().shouldBeEmpty()

        repeat(2) { add("$it.png", PICTURE).statusCode() shouldBe CREATED }
        val full = add("3.png", PICTURE)
        full.statusCode() shouldBe CONFLICT
        oauth.json(full)["detail"] shouldBe "A case has at most 2 files"
        stored().size shouldBe 2
    }

    @Test
    fun `a file goes by itself, with its case or with the player the case is about`() {
        val (first, _) = List(2) { oauth.json(add("$it.png", PICTURE)) }
        val colleague = testUsers.token(testUsers.create(BuiltInRole.MODERATOR.id))
        oauth.call("DELETE", "$files/${first["id"]}", colleague).statusCode() shouldBe FORBIDDEN
        stored().size shouldBe 2
        oauth.call("DELETE", "$files/${first["id"]}", moderator).statusCode() shouldBe NO_CONTENT
        oauth.call("DELETE", "$files/${first["id"]}", moderator).statusCode() shouldBe NOT_FOUND
        stored().size shouldBe 1

        val admin = testUsers.token(testUsers.create(BuiltInRole.ADMIN.id))
        oauth.call("DELETE", "$CASES_PATH/$case", admin).statusCode() shouldBe NO_CONTENT
        stored().shouldBeEmpty()

        val report = NewReport(UUID.randomUUID(), people.create().uuid, "Cheating", Instant.EPOCH, null)
        val next = cases.report(UUID.randomUUID(), reported.uuid, report).id
        oauth.upload("$CASES_PATH/$next/files?name=a.png", moderator, PICTURE, BINARY).statusCode() shouldBe CREATED
        privacy.erasePlayer(Actor.system("test"), reported.uuid)
        stored(next).shouldBeEmpty()
    }

    private fun add(
        name: String,
        content: ByteArray,
        encoded: Boolean = false,
    ): HttpResponse<String> {
        val given = if (encoded) name else URLEncoder.encode(name, Charsets.UTF_8)
        return oauth.upload("$files?name=$given", moderator, content, BINARY)
    }

    private fun ticket(
        token: String = moderator,
        of: UUID = case,
    ) = oauth.json(oauth.call("POST", "$CASES_PATH/$of/files/view-ticket", token))["ticket"].toString()

    private fun look(
        file: Map<*, *>,
        ticket: String,
        range: String? = null,
    ) = oauth.download("/api/v1/case-files/${file["id"]}?ticket=$ticket", token = null, range)

    private fun HttpResponse<*>.header(name: String) = headers().firstValue(name).orElse("")

    private fun stored(of: UUID = case) = objects.list(CaseFile.keysOf(of))

    private companion object {
        val BINARY = MediaType.APPLICATION_OCTET_STREAM_VALUE
        val PICTURE = "\u0089PNG\r\n\u001a\n and the rest of it".toByteArray(Charsets.ISO_8859_1)
        val VIDEO =
            "\u0000\u0000\u0000\u0020ftypisom".toByteArray(Charsets.ISO_8859_1) + ByteArray(100) { it.toByte() }
        const val OK = 200
        const val CREATED = 201
        const val NO_CONTENT = 204
        const val PARTIAL = 206
        const val BAD_REQUEST = 400
        const val UNAUTHORIZED = 401
        const val FORBIDDEN = 403
        const val NOT_FOUND = 404
        const val CONFLICT = 409
        const val TOO_LARGE = 413
        const val NOT_SATISFIABLE = 416
    }
}
