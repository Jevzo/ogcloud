package io.ogwars.cloud.controller.imports

import io.ogwars.cloud.controller.leader.LeaderService
import io.ogwars.cloud.domain.job.Job
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/** How one attempt at an import stands. */
sealed interface ImportState {
    data class Running(
        val progress: ImportProgress,
        /** Null while it waits for another import to end. */
        val since: Instant?,
    ) : ImportState

    data class Imported(
        val message: String,
    ) : ImportState

    /** The pack's fault: another attempt would end the same. */
    data class Refused(
        val reason: String,
    ) : ImportState

    data class Broken(
        val reason: String,
    ) : ImportState
}

/**
 * Runs imports beside the job runner, whose loop every other job waits in. It belongs to the leader: losing the Lease
 * interrupts what runs, and the next leader's job step finds no attempt here and starts one.
 */
@Component
class PackImportWorker(
    private val importer: PackImporter,
    private val clock: Clock,
) : LeaderService {
    private val log = LoggerFactory.getLogger(javaClass)
    private val attempts = ConcurrentHashMap<UUID, Attempt>()
    private var executor: ExecutorService? = null

    private class Attempt {
        @Volatile
        var state: ImportState = ImportState.Running(ImportProgress(0, 0, "Waiting for another import"), null)

        @Volatile
        var endedAt: Instant? = null
        var future: Future<*>? = null
    }

    @Synchronized
    override fun startLeading() {
        executor = Executors.newFixedThreadPool(CONCURRENT, Thread.ofVirtual().name("pack-import-", 0).factory())
    }

    @Synchronized
    override fun stopLeading() {
        val stopping = executor ?: return
        executor = null
        stopping.shutdownNow()
        if (!stopping.awaitTermination(STOP_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            log.error("Imports did not stop within {} s", STOP_TIMEOUT_SECONDS)
        }
        attempts.clear()
    }

    fun state(jobId: UUID): ImportState? = attempts[jobId]?.state

    @Synchronized
    fun start(job: Job) {
        val running = checkNotNull(executor) { "This controller does not lead" }
        // An ended attempt is kept, as the job runner may have to read its result again before it is saved.
        val old = clock.instant().minus(KEEP_ENDED)
        attempts.values.removeIf { it.endedAt?.isBefore(old) == true }
        val attempt = Attempt()
        attempts[job.id] = attempt
        attempt.future = running.submit { run(job, attempt) }
    }

    /** Interrupts the attempt if it still runs and forgets it. */
    fun drop(jobId: UUID) {
        attempts.remove(jobId)?.future?.cancel(true)
    }

    private fun run(
        job: Job,
        attempt: Attempt,
    ) {
        val since = clock.instant()
        attempt.state =
            try {
                ImportState.Imported(short(importer.import(job) { attempt.state = ImportState.Running(it, since) }))
            } catch (e: PackRefusedException) {
                ImportState.Refused(short(e.message.orEmpty()))
            } catch (e: Throwable) {
                // Errors too: an attempt that never ends keeps its slot until the hour is up.
                log.error("Import job {} broke off", job.id, e)
                ImportState.Broken(short(e.message ?: e.javaClass.simpleName))
            }
        attempt.endedAt = clock.instant()
    }

    /** A job's message is stored and sent with every event about it, and a pack can have thousands of notes. */
    private fun short(message: String): String =
        if (message.length <= MAX_MESSAGE) message else message.take(MAX_MESSAGE) + "…"

    private companion object {
        const val MAX_MESSAGE = 2_000

        /** Two, so one large pack does not hold up a small one. */
        const val CONCURRENT = 2
        const val STOP_TIMEOUT_SECONDS = 10L
        val KEEP_ENDED: Duration = Duration.ofHours(1)
    }
}
