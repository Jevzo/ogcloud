package io.ogwars.cloud.controller.jobs

import io.ogwars.cloud.controller.leader.LeaderLoop
import io.ogwars.cloud.domain.job.Job
import io.ogwars.cloud.domain.job.JobKinds
import io.ogwars.cloud.domain.job.JobState
import io.ogwars.cloud.domain.store.JobStore
import io.ogwars.cloud.domain.store.StaleUpdateException
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Advances every active job by one step per tick on the leader. Each write is fenced by the job's version, so a
 * deposed leader cannot overwrite the new leader's progress (D-0069). A step that keeps failing is tried again for a
 * while, with the reason in the job's message, and then ends the job, so it does not hold up the others for ever.
 */
@Component
class JobRunner(
    private val jobs: JobStore,
    handlers: List<JobHandler>,
    private val events: JobEvents,
    private val clock: Clock,
    private val meters: MeterRegistry,
) : LeaderLoop {
    private val log = LoggerFactory.getLogger(javaClass)
    private val handlers = handlers.associateBy { it.kind }

    /** When each job whose last step failed is tried again; only the leader's loop uses it. */
    private val retryAt = mutableMapOf<UUID, Instant>()

    override val name = NAME
    override val interval: Duration = Duration.ofSeconds(INTERVAL_SECONDS)

    override fun runOnce() {
        val active = jobs.findActive()
        retryAt.keys.retainAll(active.mapTo(HashSet()) { it.id })
        var exclusiveRunning = active.any(::holdsUpOthers)
        active.forEach { job ->
            if (job.kind in JobKinds.EXCLUSIVE && job.state == JobState.QUEUED) {
                if (exclusiveRunning) return@forEach
                exclusiveRunning = true
            }
            if (retryAt[job.id]?.isAfter(clock.instant()) != true) advanceGuarded(job)
        }
    }

    private fun holdsUpOthers(job: Job) =
        job.kind in JobKinds.EXCLUSIVE && job.state == JobState.RUNNING &&
            handlers[job.kind]?.holdsUpOthers(job) != false

    private fun advanceGuarded(queued: Job) {
        var job = queued
        try {
            if (queued.state == JobState.QUEUED) job = start(queued)
            advance(job)
            retryAt -= job.id
        } catch (e: StaleUpdateException) {
            log.warn("Job {} was changed by another leader; leaving it", job.id, e)
        } catch (e: Exception) {
            log.error("Step of job {} ({}) failed", job.id, job.kind, e)
            Counter
                .builder(FAILURES_METRIC)
                .tag("kind", job.kind)
                .register(meters)
                .increment()
            retryAt[job.id] = clock.instant() + RETRY_PAUSE
            if (job.state == JobState.RUNNING) report(job, e)
        }
    }

    /** Says in the job why it does not go on, and ends it when that has been so for too long. */
    private fun report(
        job: Job,
        failure: Exception,
    ) {
        val now = clock.instant()
        val since = job.progress[FAILING_SINCE]?.let { Instant.ofEpochMilli(it.toLong()) } ?: now
        val reason = (failure.message ?: failure.javaClass.simpleName).take(MAX_REASON)
        val reported =
            if (Duration.between(since, now) >= GIVE_UP_AFTER) {
                job.copy(state = JobState.FAILED, finishedAt = now, message = reason)
            } else {
                val progress = job.progress + (FAILING_SINCE to since.toEpochMilli().toString())
                job.copy(progress = progress, message = "$reason; trying again")
            }
        try {
            if (reported != job) save(job, reported)
        } catch (e: Exception) {
            // The database is away as well, probably; the next failure is reported instead.
            log.warn("Could not record why job {} failed", job.id, e)
        }
    }

    private fun start(queued: Job): Job =
        save(queued, queued.copy(state = JobState.RUNNING, startedAt = clock.instant(), message = "started"))

    private fun advance(job: Job) {
        val now = clock.instant()
        val step =
            handlers[job.kind]?.step(job.copy(progress = job.progress - FAILING_SINCE))
                ?: JobStep.Failed("Unknown job kind ${job.kind}")
        val next =
            when (step) {
                is JobStep.Continue -> {
                    job.copy(
                        progress = step.progress,
                        completedSteps = step.completedSteps,
                        totalSteps = step.totalSteps,
                        message = step.message,
                    )
                }

                is JobStep.Succeeded -> {
                    job.copy(
                        state = JobState.SUCCEEDED,
                        finishedAt = now,
                        completedSteps = job.totalSteps,
                        message = step.message,
                    )
                }

                is JobStep.Failed -> {
                    job.copy(state = JobState.FAILED, finishedAt = now, message = step.message)
                }
            }
        if (next != job) save(job, next)
    }

    private fun save(
        before: Job,
        after: Job,
    ): Job {
        val saved = jobs.update(after)
        if (before.state != after.state || before.completedSteps != after.completedSteps ||
            before.message != after.message
        ) {
            events.progress(saved)
        }
        if (after.state.isFinished) log.info("Job {} ({}) {}: {}", after.id, after.kind, after.state, after.message)
        return saved
    }

    companion object {
        const val NAME = "job-runner"
        private const val INTERVAL_SECONDS = 2L
        private const val FAILING_SINCE = "failing-since"
        private const val MAX_REASON = 300

        /** Some steps wait out several HTTP timeouts, and every job shares this one loop. */
        private val RETRY_PAUSE: Duration = Duration.ofSeconds(30)
        private val GIVE_UP_AFTER: Duration = Duration.ofHours(1)
        private const val FAILURES_METRIC = "ogcloud.controller.job.step.failures"
    }
}
