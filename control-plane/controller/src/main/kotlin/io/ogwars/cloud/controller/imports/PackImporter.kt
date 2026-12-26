package io.ogwars.cloud.controller.imports

import io.ogwars.cloud.controller.config.ImportProperties
import io.ogwars.cloud.controller.imports.PackIndex.Companion.printable
import io.ogwars.cloud.controller.runtime.ArtifactFetcher
import io.ogwars.cloud.controller.runtime.Digests
import io.ogwars.cloud.controller.runtime.DownloadTooLargeException
import io.ogwars.cloud.controller.runtime.HashMismatchException
import io.ogwars.cloud.controller.runtime.HttpStatusException
import io.ogwars.cloud.controller.runtime.VerifiedDownloads
import io.ogwars.cloud.controller.runtime.withTempFile
import io.ogwars.cloud.controller.template.TemplateVersions
import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.job.Job
import io.ogwars.cloud.domain.job.JobKinds
import io.ogwars.cloud.domain.runtime.RuntimeProfile
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.ObjectStore
import io.ogwars.cloud.domain.template.PackKeys
import io.ogwars.cloud.domain.template.TemplateKeys
import io.ogwars.cloud.domain.template.TemplateSource
import io.ogwars.cloud.domain.template.TemplateVersion
import io.ogwars.cloud.storage.TemplateArchive
import io.ogwars.cloud.storage.WrongSizeException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.io.EOFException
import java.io.IOException
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.util.zip.ZipException
import java.util.zip.ZipFile

/** How far an import is, for the job. */
data class ImportProgress(
    val done: Int,
    val total: Int,
    val message: String,
)

/**
 * Turns the pack of one `template.import` job into a template version (D-0273). The version has the job's id and the
 * archive's bytes depend on the pack alone, so an import that starts over, on another leader too, ends the same.
 */
@Component
class PackImporter(
    private val groups: GroupStore,
    private val versions: TemplateVersions,
    private val objects: ObjectStore,
    private val rules: PackRules,
    formats: List<PackFormat>,
    private val modrinth: ModrinthPacks,
    fetcher: ArtifactFetcher,
    private val properties: ImportProperties,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val formats = formats.associateBy { it.id }
    private val downloads = VerifiedDownloads(fetcher)
    private val maxBytes = properties.maxSize.toBytes()

    /** Returns what to tell the operator. Throws [PackRefusedException] when trying again would not help. */
    fun import(
        job: Job,
        report: (ImportProgress) -> Unit,
    ): String {
        val groupId = GroupId(job.payload[JobKinds.GROUP_ID] ?: refuse("The job names no group"))
        val group = groups.find(groupId)?.value ?: refuse("Group $groupId no longer exists")
        val profile =
            RuntimeProfile.find(group.profileId)?.takeIf { it.loader != null }
                ?: refuse("Modpacks need a mod loader, and $groupId runs ${group.profileId}")
        versions.imported(group, job.id)?.let { return "Imported as version ${it.id}${activation(it.promoted)}" }
        report(ImportProgress(0, 0, "Reading the pack"))
        val result = withPack(job) { pack -> build(job, group, profile, pack, report) }
        discardStaged(job)
        return result
    }

    private fun <T> withPack(
        job: Job,
        use: (Path) -> T,
    ): T {
        val versionId = job.payload[JobKinds.MODRINTH_VERSION]
        if (versionId != null) return download("The pack", modrinth.find(versionId), maxBytes, use)
        val key = PackKeys.of(job.id)
        val staged = objects.head(key) ?: refuse("The uploaded pack is gone; upload it again")
        if (staged.sizeBytes > maxBytes) refuse(rules.tooLarge())
        return withTempFile { file ->
            Files.newOutputStream(file).use { objects.download(key, it) }
            use(file)
        }
    }

    private fun build(
        job: Job,
        group: Group,
        profile: RuntimeProfile,
        pack: Path,
        report: (ImportProgress) -> Unit,
    ): String =
        open(pack).use { zip ->
            // Checked before anything lists them.
            if (zip.size() > properties.maxFiles) {
                refuse("The pack has ${zip.size()} entries; at most ${properties.maxFiles} are read")
            }
            val format = job.payload[JobKinds.PACK_FORMAT]
            val plan = (formats[format] ?: refuse("Unknown pack format $format")).plan(ZipContent(zip), profile)
            withTempFile { archive ->
                write(zip, plan, archive, report)
                report(ImportProgress(plan.files.size, plan.files.size, "Storing the template"))
                val promoted = store(job, group, archive)
                describe(plan, promoted)
            }
        }

    // Old Windows tools write names in the DOS code page without saying so, and Java then finds no valid UTF-8.
    private fun open(pack: Path): ZipFile {
        if (ZipDirectory.announcedBytes(pack) > MAX_DIRECTORY_BYTES) {
            refuse("The pack's table of contents is larger than $MAX_DIRECTORY_BYTES bytes")
        }
        return try {
            ZipFile(pack.toFile())
        } catch (_: ZipException) {
            try {
                ZipFile(pack.toFile(), DOS)
            } catch (e: ZipException) {
                refuse("The pack is not a readable zip: ${e.message}")
            }
        }
    }

    private class ZipContent(
        private val zip: ZipFile,
    ) : PackContent {
        override val entries: List<PackEntry> =
            zip
                .stream()
                .filter { !it.isDirectory }
                .map { PackEntry(it.name, it.size) }
                .toList()

        override fun read(name: String): ByteArray? {
            val entry = zip.getEntry(name) ?: return null
            val bytes = zip.getInputStream(entry).use { it.readNBytes(MAX_READ_BYTES + 1) }
            if (bytes.size > MAX_READ_BYTES) {
                throw PackRefusedException("${printable(name)} is larger than $MAX_READ_BYTES bytes")
            }
            return bytes
        }
    }

    private fun write(
        zip: ZipFile,
        plan: PackPlan,
        target: Path,
        report: (ImportProgress) -> Unit,
    ) {
        var left = maxBytes
        TemplateArchive(Files.newOutputStream(target).buffered()).use { archive ->
            plan.files.entries.forEachIndexed { done, (path, source) ->
                if (Thread.interrupted()) throw InterruptedException("Stopped before $path")
                report(ImportProgress(done, plan.files.size, "Adding $path"))
                left -=
                    when (source) {
                        is PackSource.Entry -> {
                            addEntry(archive, path, zip, source.name)
                        }

                        is PackSource.Download -> {
                            download(path, source, left) { file ->
                                Files.size(file).also { archive.add(path, it, Files.newInputStream(file)) }
                            }
                        }
                    }
                // The pack announces its files' sizes, but only the bytes that came count.
                if (left < 0) refuse(rules.tooLarge())
            }
        }
    }

    private fun addEntry(
        archive: TemplateArchive,
        path: String,
        zip: ZipFile,
        name: String,
    ): Long {
        val entry = zip.getEntry(name)
        try {
            archive.add(path, entry.size, zip.getInputStream(entry))
        } catch (e: ZipException) {
            damaged(name, e)
        } catch (e: EOFException) {
            damaged(name, e)
        } catch (e: WrongSizeException) {
            damaged(name, e)
        }
        return entry.size
    }

    private fun damaged(
        name: String,
        cause: IOException,
    ): Nothing = refuse("The pack's zip is damaged at ${printable(name)}: ${cause.message}")

    private fun <T> download(
        what: String,
        source: PackSource.Download,
        limit: Long,
        use: (Path) -> T,
    ): T =
        try {
            downloads.use(
                source.url,
                mapOf(Digests.SHA_1 to source.sha1, Digests.SHA_512 to source.sha512),
                limit,
                use,
            )
        } catch (e: HttpStatusException) {
            if (e.status in GONE) refuse("${printable(what)} is no longer at ${printable(source.url.toString())}")
            throw e
        } catch (_: HashMismatchException) {
            // A cut-off download fails before its hash is read, so these are other bytes, and would be again.
            refuse("${printable(what)} is not the file the pack names: its hash differs")
        } catch (_: DownloadTooLargeException) {
            refuse(rules.tooLarge())
        }

    private fun store(
        job: Job,
        group: Group,
        archive: Path,
    ): Boolean {
        val key = TemplateKeys.of(group.id, job.id)
        val sha256 = Digests.of(Files.newInputStream(archive), Digests.SHA_256)
        Files.newInputStream(archive).use { objects.upload(key, it) }
        val version =
            TemplateVersion(
                job.id,
                group.id,
                key,
                sha256,
                Files.size(archive),
                TemplateSource.IMPORT,
                job.createdBy,
                clock.instant(),
            )
        return versions.add(group, version).promoted
    }

    private fun describe(
        plan: PackPlan,
        promoted: Boolean,
    ): String {
        val imported = "${plan.name}: ${plan.files.size} files imported${activation(promoted)}"
        return if (plan.warnings.isEmpty()) imported else "$imported. Note: ${plan.warnings.joinToString("; ")}"
    }

    private fun activation(promoted: Boolean) =
        if (promoted) ", new servers start from it" else ", make it active to use it"

    /** The version exists, so a pack that stays behind only waits for the cleanup loop. */
    private fun discardStaged(job: Job) {
        if (JobKinds.MODRINTH_VERSION in job.payload) return
        try {
            objects.delete(PackKeys.of(job.id))
        } catch (e: Exception) {
            log.warn("The staged pack of job {} stays until the cleanup", job.id, e)
        }
    }

    private fun refuse(reason: String): Nothing = throw PackRefusedException(reason)

    private companion object {
        /** Of a file that describes the pack; real ones have a few hundred kilobytes. */
        const val MAX_READ_BYTES = 4 * 1024 * 1024

        /** Java holds it in memory; the most files a pack may have need about 4 MB. */
        const val MAX_DIRECTORY_BYTES = 32L * 1024 * 1024
        val GONE = setOf(404, 410)
        val DOS: Charset = Charset.forName("IBM437")
    }
}
