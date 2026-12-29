package io.ogwars.cloud.api.cases

import io.ogwars.cloud.api.events.Announcements
import io.ogwars.cloud.api.web.UploadShare
import io.ogwars.cloud.api.web.Uploads
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.common.IdGenerator
import io.ogwars.cloud.domain.moderation.Case
import io.ogwars.cloud.domain.moderation.CaseFile
import io.ogwars.cloud.domain.moderation.CaseFileType
import io.ogwars.cloud.domain.store.CaseFileStore
import io.ogwars.cloud.domain.store.ConflictException
import io.ogwars.cloud.domain.store.ObjectStore
import org.slf4j.LoggerFactory
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.stereotype.Service
import org.springframework.util.unit.DataSize
import java.io.InputStream
import java.io.OutputStream
import java.time.Clock
import java.util.UUID

/** `ogcloud.case-files.*` */
@ConfigurationProperties("ogcloud.case-files")
data class CaseFileProperties(
    val maxSize: DataSize = DataSize.ofMegabytes(DEFAULT_MEGABYTES),
    val maxPerCase: Int = 20,
) {
    init {
        require(maxSize.toBytes() > 0 && maxPerCase > 0) { "The limits of files on cases must be positive" }
    }

    private companion object {
        const val DEFAULT_MEGABYTES = 500L
    }
}

/** Pictures and videos on cases (D-0363); what a file is, its own first bytes say. */
@Service
class CaseFiles(
    private val cases: Cases,
    private val files: CaseFileStore,
    private val objects: ObjectStore,
    private val uploads: Uploads,
    private val announcements: Announcements,
    private val ids: IdGenerator,
    private val clock: Clock,
    val limits: CaseFileProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Streams [body] into storage; [declaredLength] is -1 when the client sent none. */
    fun add(
        worker: CaseWorker,
        caseId: UUID,
        name: String,
        body: InputStream,
        declaredLength: Long,
    ): CaseFile {
        val case = cases.get(worker.holder, caseId)
        CaseFile.requireValidName(name)
        // Before all of it is sent; the store looks again.
        if (files.list(caseId).size >= limits.maxPerCase) throw ConflictException(full())
        val id = ids.next()
        val key = CaseFile.keyOf(caseId, id)
        lateinit var type: CaseFileType
        val stored =
            uploads.store(
                key,
                body,
                declaredLength,
                limits.maxSize,
                CaseFileType.HEAD_BYTES,
                UploadShare.CASE_FILES,
            ) { head ->
                type = requireNotNull(CaseFileType.of(head)) { NOT_ONE }
            }
        val file = CaseFile(id, caseId, name, type, stored.sizeBytes, worker.holder.who, clock.instant())
        try {
            files.add(file, limits.maxPerCase)
        } catch (e: RuntimeException) {
            // After any other failure its row may stand all the same; if not, the cleanup finds the file.
            if (e is ConflictException || e is NoSuchElementException) discard(listOf(key))
            throw e
        }
        announcements.case(worker.actor, case)
        return file
    }

    fun list(caseId: UUID): List<CaseFile> = files.list(caseId)

    /** Those on every case about somebody. */
    fun about(playerUuid: UUID): List<CaseFile> = files.about(playerUuid)

    /** Those that somebody added, on any case. */
    fun addedBy(author: Actor): List<CaseFile> = files.addedBy(author)

    /** One of a case that the caller was allowed to see when they got their ticket. */
    fun get(
        caseId: UUID,
        id: UUID,
    ): CaseFile =
        files.find(id)?.takeIf { it.caseId == caseId } ?: throw NoSuchElementException("File $id does not exist")

    /** Only the bytes in [range] when it is given, both ends included. */
    fun download(
        file: CaseFile,
        target: OutputStream,
        range: LongRange?,
    ) = objects.download(file.objectKey, target, range)

    fun delete(
        worker: CaseWorker,
        caseId: UUID,
        id: UUID,
    ) {
        val case = cases.get(worker.holder, caseId)
        val file = get(caseId, id)
        worker.requireMayDelete(file.addedBy)
        files.delete(id)
        discard(listOf(file.objectKey))
        announcements.case(worker.actor, case)
    }

    fun deleteCase(
        worker: CaseWorker,
        caseId: UUID,
    ): Case {
        val held = files.list(caseId)
        val case = cases.delete(worker, caseId)
        discard(held.map(CaseFile::objectKey))
        return case
    }

    /** Deletes files whose records are gone; what storage does not take now, the controller's cleanup deletes later. */
    fun discard(keys: Collection<String>) {
        if (keys.isEmpty()) return
        try {
            objects.deleteAll(keys)
        } catch (e: RuntimeException) {
            log.warn("Could not delete {} files of cases; the cleanup will", keys.size, e)
        }
    }

    private fun full() = "A case has at most ${limits.maxPerCase} files"

    private companion object {
        const val NOT_ONE = "Only pictures (PNG, JPEG, WebP) and videos (MP4, WebM) can be added"
    }
}
