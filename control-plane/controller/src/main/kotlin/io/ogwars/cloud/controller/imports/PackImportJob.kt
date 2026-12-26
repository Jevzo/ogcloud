package io.ogwars.cloud.controller.imports

import io.ogwars.cloud.controller.config.ImportProperties
import io.ogwars.cloud.controller.jobs.JobHandler
import io.ogwars.cloud.controller.jobs.JobStep
import io.ogwars.cloud.controller.jobs.inWords
import io.ogwars.cloud.domain.job.Job
import io.ogwars.cloud.domain.job.JobKinds
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * Follows the worker's attempt at an import. Attempts are counted in the job, so a pack that brings the controller down
 * is not tried for ever by one leader after the other.
 */
@Component
class PackImportJob(
    private val worker: PackImportWorker,
    private val properties: ImportProperties,
    private val clock: Clock,
) : JobHandler {
    override val kind = JobKinds.TEMPLATE_IMPORT

    override fun step(job: Job): JobStep =
        when (val state = worker.state(job.id)) {
            null -> begin(job)
            is ImportState.Running -> follow(job, state)
            is ImportState.Imported -> JobStep.Succeeded(state.message)
            is ImportState.Refused -> JobStep.Failed(state.reason)
            is ImportState.Broken -> brokenOff(job, state.reason)
        }

    private fun begin(job: Job): JobStep {
        val retryAt = job.progress[RETRY_AT]?.let(Instant::parse)
        if (retryAt != null && clock.instant().isBefore(retryAt)) {
            return JobStep.Continue(job.progress, job.completedSteps, job.totalSteps, job.message)
        }
        val attempt = attempts(job) + 1
        if (attempt > MAX_ATTEMPTS) {
            return JobStep.Failed("The controller stopped during each of $MAX_ATTEMPTS attempts")
        }
        worker.start(job)
        return JobStep.Continue(mapOf(ATTEMPT to attempt.toString()), 0, 0, "Starting")
    }

    private fun follow(
        job: Job,
        state: ImportState.Running,
    ): JobStep {
        val deadline = state.since?.plus(properties.attemptTimeout)
        if (deadline != null && clock.instant().isAfter(deadline)) {
            return brokenOff(job, "took longer than ${properties.attemptTimeout.inWords()}")
        }
        return JobStep.Continue(job.progress, state.progress.done, state.progress.total, state.progress.message)
    }

    private fun brokenOff(
        job: Job,
        reason: String,
    ): JobStep {
        worker.drop(job.id)
        // The attempt is running even when saving its number failed.
        val attempt = attempts(job).coerceAtLeast(1)
        if (attempt >= MAX_ATTEMPTS) return JobStep.Failed("Attempt $attempt failed as well: $reason")
        val retryAt = clock.instant().plus(RETRY_DELAY.multipliedBy(attempt.toLong()))
        return JobStep.Continue(
            job.progress + mapOf(ATTEMPT to attempt.toString(), RETRY_AT to retryAt.toString()),
            0,
            0,
            "Attempt $attempt failed, trying again soon: $reason",
        )
    }

    private fun attempts(job: Job): Int = job.progress[ATTEMPT]?.toIntOrNull() ?: 0

    private companion object {
        const val ATTEMPT = "attempt"
        const val RETRY_AT = "retryAt"
        const val MAX_ATTEMPTS = 3

        /** Times the attempt, so a short outage is outlived. */
        val RETRY_DELAY: Duration = Duration.ofSeconds(30)
    }
}
