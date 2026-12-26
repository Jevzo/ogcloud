package io.ogwars.cloud.controller.imports

import io.ogwars.cloud.contracts.internal.v1.ActiveTemplate
import io.ogwars.cloud.controller.TestValkey
import io.ogwars.cloud.controller.config.BedrockProperties
import io.ogwars.cloud.controller.config.ImportProperties
import io.ogwars.cloud.controller.config.RuntimeProperties
import io.ogwars.cloud.controller.imports.PackFixtures.file
import io.ogwars.cloud.controller.imports.PackFixtures.hash
import io.ogwars.cloud.controller.imports.PackFixtures.index
import io.ogwars.cloud.controller.imports.PackFixtures.pack
import io.ogwars.cloud.controller.jobs.JobStep
import io.ogwars.cloud.controller.jobs.JobsFixture
import io.ogwars.cloud.controller.runtime.ArtifactFetcher
import io.ogwars.cloud.controller.runtime.CatalogBundlePlan
import io.ogwars.cloud.controller.runtime.HttpArtifactFetcher
import io.ogwars.cloud.controller.runtime.InMemoryObjectStore
import io.ogwars.cloud.controller.template.InMemoryTemplateVersionStore
import io.ogwars.cloud.controller.template.TemplateVersions
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.job.Job
import io.ogwars.cloud.domain.job.JobKinds
import io.ogwars.cloud.domain.job.JobState
import io.ogwars.cloud.domain.store.ReadModelKind
import io.ogwars.cloud.domain.template.PackKeys
import io.ogwars.cloud.domain.template.TemplateKeys
import io.ogwars.cloud.domain.template.TemplateSource
import io.ogwars.cloud.livestate.ValkeyReadModelStore
import com.sun.net.httpserver.HttpServer
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.util.unit.DataSize
import tools.jackson.databind.json.JsonMapper
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.nio.charset.Charset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.time.Duration.Companion.seconds

/** Whole imports: the job on PostgreSQL, a local HTTP server as Modrinth and its CDN. */
class PackImportTest {
    private val modded = group(id = "modded", profileId = "fabric-26.3")
    private val smp = group(GroupType.STATIC, id = "smp", profileId = "fabric-26.3")
    private val paper = group(id = "lobby")
    private val fixture = JobsFixture(listOf(paper, modded, smp))
    private val files = mutableMapOf<String, ByteArray>()
    private val requested = mutableListOf<String>()

    /** Set by tests that need to act while a file is being downloaded. */
    @Volatile
    private var onRequest: (String) -> Unit = {}
    private val server =
        HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            executor = Executors.newVirtualThreadPerTaskExecutor()
            createContext("/") { exchange ->
                val path = exchange.requestURI.path
                synchronized(requested) { requested += path }
                onRequest(path)
                val content = files[path]
                if (content == null) {
                    exchange.sendResponseHeaders(NOT_FOUND, -1)
                } else {
                    exchange.sendResponseHeaders(OK, content.size.toLong())
                    exchange.responseBody.write(content)
                }
                exchange.close()
            }
            start()
        }
    private val origin = "http://localhost:${server.address.port}"
    private val properties =
        ImportProperties(
            maxSize = DataSize.ofKilobytes(MAX_KILOBYTES),
            maxFiles = MAX_FILES,
            allowedOrigins = setOf(URI(origin)),
            modrinthApi = URI(origin),
        )
    private val objects = InMemoryObjectStore()
    private val store = InMemoryTemplateVersionStore()
    private val readModels = ValkeyReadModelStore(TestValkey.connection)
    private val leaders = mutableListOf<PackImportWorker>()

    /** A controller that leads: its own worker and job runner on the shared stores. */
    private inner class Leader(
        fetcher: ArtifactFetcher = HttpArtifactFetcher(RuntimeProperties()),
    ) {
        private val f = fixture.f
        private val versions =
            TemplateVersions(
                f.servers,
                f.groupStore,
                store,
                readModels,
                f.unsaved,
                objects,
                f.pods,
                { UUID.randomUUID() },
                f.clock,
            )
        private val rules = PackRules(CatalogBundlePlan(RuntimeProperties(), BedrockProperties()), properties)
        val worker =
            PackImportWorker(
                PackImporter(
                    f.groupStore,
                    versions,
                    objects,
                    rules,
                    listOf(ModrinthFormat(rules, properties), ServerPackFormat(rules)),
                    ModrinthPacks(fetcher, properties),
                    fetcher,
                    properties,
                    f.clock,
                ),
                f.clock,
            ).also {
                it.startLeading()
                leaders += it
            }
        val runner = fixture.runner(PackImportJob(worker, properties, f.clock))
    }

    @AfterEach
    fun stop() {
        leaders.forEach(PackImportWorker::stopLeading)
        server.stop(0)
    }

    @Test
    fun `an uploaded pack becomes the version of the job's id`() {
        val job = upload(pack(index(listOf(served("mods/a.jar"))), mapOf("overrides/config/a.toml" to "a = 1")))

        val done = Leader().end(job)

        done.state shouldBe JobState.SUCCEEDED
        done.message shouldBe "Cobble Pack 1.4.0: 2 files imported, make it active to use it"
        val version = requireNotNull(store.find(job))
        version.source shouldBe TemplateSource.IMPORT
        version.createdBy shouldBe JobsFixture.ADMIN
        val archive = objects.objects.getValue(version.objectKey)
        version.sizeBytes shouldBe archive.size.toLong()
        version.sha256 shouldBe hash("SHA-256", archive)
        unpacked(archive) shouldBe mapOf("config/a.toml" to "a = 1", "mods/a.jar" to "mods/a.jar")
        objects.objects.keys.none { it.startsWith(PackKeys.PREFIX) } shouldBe true
        fixture.f.groupStore
            .find(modded.id)
            ?.value
            ?.activeTemplateVersionId shouldBe null
    }

    @Test
    fun `a STATIC group starts from an imported pack at once`() {
        val job = upload(pack(index(listOf(served("mods/a.jar")))), smp.id.value)

        Leader().end(job).message shouldContain "new servers start from it"

        ActiveTemplate
            .parseFrom(readModels.get(ReadModelKind.ACTIVE_TEMPLATE, "smp"))
            .objectKey shouldBe "templates/smp/$job.tar.gz"
    }

    @Test
    fun `a server pack becomes a version without its operators and server jar`() {
        val files =
            mapOf(
                "My Pack/mods/a.jar" to "jar",
                "My Pack/config/a.toml" to "a = 1",
                "My Pack/world/level.dat" to "level",
                "My Pack/ops.json" to "[]",
                "My Pack/server.jar" to "server",
                "My Pack/run.sh" to "java -jar server.jar",
            )
        val job = upload(pack(index = null, overrides = files), format = JobKinds.SERVER_PACK)

        val done = Leader().end(job)

        done.state shouldBe JobState.SUCCEEDED
        done.message shouldBe
            "Server pack: 3 files imported, make it active to use it. Note: the pack does not name its Minecraft " +
            "version or mod loader, so the group's fabric-26.3 is assumed; left out the pack's operators, whitelist or bans"
        unpacked(objects.objects.getValue(requireNotNull(store.find(job)).objectKey)) shouldBe
            mapOf("config/a.toml" to "a = 1", "mods/a.jar" to "jar", "world/level.dat" to "level")
    }

    @Test
    fun `a Modrinth version is looked up and its pack downloaded`() {
        val pack = pack(index(listOf(served("mods/a.jar"))))
        modrinthVersion("cobble14", "Cobble Pack 1.4.0.mrpack", pack)

        val done = Leader().end(link("cobble14"))

        done.state shouldBe JobState.SUCCEEDED
        store.findByGroup(modded.id).size shouldBe 1
    }

    @Test
    fun `a version that is missing or no modpack fails at once`() {
        modrinthVersion("justamod", "fabric-api.jar", ByteArray(1))
        val leader = Leader()

        leader.end(link("nothere1")).message shouldBe "Modrinth has no version nothere1"
        leader.end(link("justamod")).message shouldContain "is not a modpack"
        requested.count { it == "/v2/version/nothere1" } shouldBe 1
    }

    @Test
    fun `warnings end up in the job's result`() {
        val needs = mapOf("minecraft" to "26.3", "fabric-loader" to "0.19.4")
        val job = upload(pack(index(listOf(served("mods/a.jar")), needs)))

        Leader().end(job).message shouldContain "Note: the pack asks for fabric-loader 0.19.4"
    }

    @Test
    fun `refused packs leave no version`() {
        val leader = Leader()

        leader.end(upload("not a zip".toByteArray())).message shouldContain "not a readable zip"
        // The directory's size stands 10 bytes before the zip's end.
        val bloated = pack().also { it[it.size - 7] = 0x40 }
        leader.end(upload(bloated)).message shouldContain "table of contents"
        leader.end(upload(pack(index = null))).message shouldContain "has no modrinth.index.json"
        leader.end(upload(pack(index(listOf(file("mods/gone.jar", url = "$origin/gone.jar")))))).message shouldContain
            "mods/gone.jar is no longer at"
        leader.end(upload(pack(), paper.id.value)).message shouldContain "lobby runs paper-26.3"
        leader.end(upload(pack(), "deleted")).message shouldContain "no longer exists"
        val many = (0..properties.maxFiles).associate { "client-overrides/$it" to "" }
        leader.end(upload(pack(overrides = many))).message shouldContain "entries"
        // The index says one byte, the server sends more than the limit.
        val large = served("mods/large.jar", "x".repeat(MAX_KILOBYTES.toInt() * 2048)) + ("fileSize" to 1)
        leader.end(upload(pack(index(listOf(large))))).message shouldContain "unpacks to more than"
        requested.count { it == "/mods/large.jar" } shouldBe 1
        leader.end(upload(pack(), format = "rar")).message shouldContain "Unknown pack format rar"
        val staged = fixture.create(JobKinds.TEMPLATE_IMPORT, payload("modded", JobKinds.MODRINTH_PACK))
        leader.end(staged).message shouldContain "upload it again"

        store.findByGroup(modded.id) shouldBe emptyList()
        objects.list("templates/") shouldBe emptyList()
    }

    @Test
    fun `a file with other bytes is refused, not tried again`() {
        val job = upload(pack(index(listOf(served("mods/a.jar", "expected")))))
        files["/mods/a.jar"] = "tampered".toByteArray()

        val done = Leader().end(job)

        done.state shouldBe JobState.FAILED
        done.message shouldContain "mods/a.jar is not the file the pack names"
        requested.count { it == "/mods/a.jar" } shouldBe 1
        store.find(job) shouldBe null
    }

    @Test
    fun `a pack with a damaged entry is refused`() {
        val pack = pack(index(), mapOf("overrides/config/a.toml" to "a = 1".repeat(100)))
        // The entry's compressed bytes follow its name; the directory at the end still lists it.
        val name = "overrides/config/a.toml"
        val at = pack.indexOf(name) + name.length
        (at until at + 4).forEach { pack[it] = -1 }

        Leader().end(upload(pack)).message shouldContain "damaged"
    }

    @Test
    fun `a pack that lies about a file's size is refused, not tried again`() {
        val pack = pack(index(), mapOf("overrides/config/a.toml" to "a = 1"))
        // The directory at the zip's end names the size a second time, 22 bytes before the name.
        val at = pack.lastIndexOf("overrides/config/a.toml") - 22
        pack[at] = 3

        val done = Leader().end(upload(pack))

        done.state shouldBe JobState.FAILED
        done.message shouldContain "damaged"
        fixture.progress.none { "trying again" in it.message } shouldBe true
    }

    @Test
    fun `an outage that lasts ends the import after three attempts`() {
        val job = upload(pack(index(listOf(served("mods/a.jar")))))
        var opened = 0

        val done =
            Leader {
                opened++
                throw IOException("no route " + "x".repeat(100_000))
            }.end(job)

        done.state shouldBe JobState.FAILED
        done.message shouldContain "Attempt 3 failed as well: no route"
        done.message.length shouldBeLessThan 3000
        opened shouldBe 3
    }

    @Test
    fun `an attempt whose start was not saved still counts as the first`() {
        val job = upload(pack(index(listOf(served("mods/a.jar")))))
        val worker =
            mockk<PackImportWorker>(relaxed = true) {
                every { state(job) } returns
                    ImportState.Broken("no route")
            }
        val unsaved = requireNotNull(fixture.jobs.find(job)).copy(progress = emptyMap())

        val step = PackImportJob(worker, properties, fixture.f.clock).step(unsaved) as JobStep.Continue

        step.message shouldBe "Attempt 1 failed, trying again soon: no route"
        step.progress["attempt"] shouldBe "1"
    }

    // Such as a stack overflow: the job must hear of it, or it holds one of two slots until the hour is up.
    @Test
    fun `an error in the importer ends the attempt like any failure`() {
        val job = upload(pack(index(listOf(served("mods/a.jar")))))

        val done = Leader { throw StackOverflowError() }.end(job)

        done.state shouldBe JobState.FAILED
        done.message shouldContain "Attempt 3 failed as well: StackOverflowError"
    }

    // Older Windows tools write names in the DOS code page, without saying so.
    @Test
    fun `a server pack with umlauts from an old Windows zip is read`() {
        val names = listOf("mods/a.jar", "config/Größe.txt")
        val zip =
            ByteArrayOutputStream()
                .also { out ->
                    ZipOutputStream(out, Charset.forName("IBM437")).use { zip ->
                        names.forEach { zip.putNextEntry(ZipEntry(it)) }
                    }
                }.toByteArray()

        val job = upload(zip, format = JobKinds.SERVER_PACK)

        Leader().end(job).state shouldBe JobState.SUCCEEDED
        unpacked(objects.objects.getValue(requireNotNull(store.find(job)).objectKey)).keys shouldBe names.toSet()
    }

    @Test
    fun `an outage is outlived`() {
        val job = upload(pack(index(listOf(served("mods/a.jar")))))
        val http = HttpArtifactFetcher(RuntimeProperties())
        var outages = 2

        val done = Leader { url -> if (outages-- > 0) throw IOException("no route") else http.open(url) }.end(job)

        done.state shouldBe JobState.SUCCEEDED
        fixture.progress.map { it.message } shouldContain "Attempt 1 failed, trying again soon: no route"
    }

    @Test
    fun `a new leader takes an import over and ends with the same bytes`() {
        val content = pack(index(listOf(served("mods/a.jar"), served("mods/b.jar"))))
        val undisturbed = upload(content)
        Leader().end(undisturbed)
        val downloading = CountDownLatch(1)
        val never = CountDownLatch(1)
        onRequest = {
            if (it == "/mods/b.jar") {
                downloading.countDown()
                never.await(HANG_SECONDS, TimeUnit.SECONDS)
            }
        }
        val job = upload(content)
        val deposed = Leader()
        deposed.runner.runOnce()
        downloading.await(HANG_SECONDS, TimeUnit.SECONDS) shouldBe true
        deposed.worker.stopLeading()
        onRequest = {}
        never.countDown()

        val done = Leader().end(job)

        done.state shouldBe JobState.SUCCEEDED
        store.find(job)?.sha256 shouldBe store.find(undisturbed)?.sha256
    }

    @Test
    fun `an attempt that hangs is stopped and tried again`() {
        val job = upload(pack(index(listOf(served("mods/a.jar")))))
        val hanging = CountDownLatch(1)
        val release = CountDownLatch(1)
        onRequest = {
            hanging.countDown()
            release.await(HANG_SECONDS, TimeUnit.SECONDS)
        }
        val leader = Leader()
        leader.runner.runOnce()
        hanging.await(HANG_SECONDS, TimeUnit.SECONDS) shouldBe true
        fixture.f.clock.advance(properties.attemptTimeout.plusSeconds(1))

        leader.runner.runOnce()

        requireNotNull(fixture.jobs.find(job)).message shouldContain "took longer than 1 hour"
        onRequest = {}
        release.countDown()
        leader.end(job).state shouldBe JobState.SUCCEEDED
    }

    @Test
    fun `an import that finished before its job was saved is not repeated`() {
        val job = upload(pack(index(listOf(served("mods/a.jar")))))
        Leader().end(job)
        val saved = requireNotNull(fixture.jobs.find(job))
        fixture.jobs.update(saved.copy(state = JobState.RUNNING, finishedAt = null))
        requested.clear()

        Leader().end(job).message shouldContain "Imported as version $job"

        requested shouldBe emptyList()
    }

    @Test
    fun `a repeated import leaves a STATIC server's newer push active`() {
        val job = upload(pack(index(listOf(served("mods/a.jar")))), smp.id.value)
        Leader().end(job)
        val saved = requireNotNull(fixture.jobs.find(job))
        fixture.jobs.update(saved.copy(state = JobState.RUNNING, finishedAt = null))
        val f = fixture.f
        f.clock.advance(JobsFixture.TICK)
        val versions =
            TemplateVersions(
                f.servers,
                f.groupStore,
                store,
                readModels,
                f.unsaved,
                objects,
                f.pods,
                { UUID.randomUUID() },
                f.clock,
            )
        val server = f.request(smp)
        val push = TemplateKeys.of(smp.id, UUID.randomUUID())
        objects.upload(push, byteArrayOf(1).inputStream())
        val pushed = versions.register(server, push, "a".repeat(64), 1)

        Leader().end(job).state shouldBe JobState.SUCCEEDED

        f.groupStore
            .find(smp.id)
            ?.value
            ?.activeTemplateVersionId shouldBe pushed.id
    }

    /** Ticks the job runner in real time, since the import runs beside it, while the test's clock passes the waits. */
    private fun Leader.end(id: UUID): Job =
        runBlocking {
            eventually(END_TIMEOUT) {
                runner.runOnce()
                fixture.f.clock.advance(JobsFixture.TICK)
                requireNotNull(fixture.jobs.find(id)).also { it.state.isFinished shouldBe true }
            }
        }

    private fun ByteArray.indexOf(text: String): Int = positions(text).first()

    private fun ByteArray.lastIndexOf(text: String): Int = positions(text).last()

    private fun ByteArray.positions(text: String): List<Int> {
        val wanted = text.toByteArray().toList()
        return (0..size - wanted.size).filter { asList().subList(it, it + wanted.size) == wanted }
    }

    private fun served(
        path: String,
        content: String = path,
    ): Map<String, Any?> {
        files["/$path"] = content.toByteArray()
        return file(path, content, url = "$origin/$path")
    }

    private fun upload(
        pack: ByteArray,
        groupId: String = "modded",
        format: String = JobKinds.MODRINTH_PACK,
    ): UUID {
        val id = fixture.create(JobKinds.TEMPLATE_IMPORT, payload(groupId, format))
        objects.upload(PackKeys.of(id), pack.inputStream())
        return id
    }

    private fun link(versionId: String): UUID =
        fixture.create(
            JobKinds.TEMPLATE_IMPORT,
            payload("modded", JobKinds.MODRINTH_PACK) + (JobKinds.MODRINTH_VERSION to versionId),
        )

    private fun payload(
        groupId: String,
        format: String,
    ) = mapOf(JobKinds.GROUP_ID to groupId, JobKinds.PACK_FORMAT to format)

    private fun modrinthVersion(
        id: String,
        filename: String,
        content: ByteArray,
    ) {
        files["/$id.file"] = content
        val hashes = mapOf("sha1" to hash("SHA-1", content), "sha512" to hash("SHA-512", content))
        val file = mapOf("url" to "$origin/$id.file", "filename" to filename, "primary" to true, "hashes" to hashes)
        files["/v2/version/$id"] =
            JsonMapper.builder().build().writeValueAsBytes(mapOf("id" to id, "files" to listOf(file)))
    }

    private fun unpacked(archive: ByteArray): Map<String, String> =
        TarArchiveInputStream(GZIPInputStream(ByteArrayInputStream(archive))).use { tar ->
            generateSequence { tar.nextEntry }.associate { it.name to tar.readAllBytes().decodeToString() }
        }

    private companion object {
        const val OK = 200
        const val NOT_FOUND = 404
        const val MAX_KILOBYTES = 64L
        const val MAX_FILES = 50
        const val HANG_SECONDS = 20L
        val END_TIMEOUT = 20.seconds
    }
}
