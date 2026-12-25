package io.ogwars.cloud.controller.jobs

import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.job.Job
import io.ogwars.cloud.domain.job.JobKinds
import io.ogwars.cloud.domain.job.JobState
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.UUID

class JobRunnerTest {
    private val j = JobsFixture(listOf(group(id = "lobby")))
    private var refusal: String? = "Infisical refused the login"
    private var steps = 0

    /** Needs two steps and remembers the first one. */
    private val handler =
        object : JobHandler {
            override val kind = JobKinds.FORWARDING_ROTATE

            override fun step(job: Job): JobStep {
                steps++
                refusal?.let { throw IllegalStateException(it) }
                return if (job.progress.isEmpty()) {
                    JobStep.Continue(mapOf("first" to "done"), 1, 2, "half-way")
                } else {
                    JobStep.Succeeded("all ${job.progress.keys} done")
                }
            }
        }
    private val runner = j.runner(handler)

    @Test
    fun `a job says why its step fails and goes on once it works`() {
        val job = j.create(JobKinds.FORWARDING_ROTATE)

        runner.runOnce()

        found(job).state shouldBe JobState.RUNNING
        found(job).message shouldBe "Infisical refused the login; trying again"
        j.progress.last().message shouldBe "Infisical refused the login; trying again"

        refusal = null
        j.f.clock.advance(Duration.ofSeconds(30))
        runner.runOnce()
        found(job).message shouldBe "half-way"
        runner.runOnce()
        found(job).message shouldBe "all [first] done"
    }

    @Test
    fun `a failing step is tried twice a minute, not on every tick`() {
        j.create(JobKinds.FORWARDING_ROTATE)

        repeat(30) {
            runner.runOnce()
            j.f.clock.advance(runner.interval)
        }

        steps shouldBe 2
    }

    @Test
    fun `a job that fails for an hour ends and lets the next one run`() {
        val job = j.create(JobKinds.FORWARDING_ROTATE)
        val next = j.create(JobKinds.GROUP_RESTART)
        repeat(119) {
            runner.runOnce()
            j.f.clock.advance(Duration.ofSeconds(30))
        }
        found(job).state shouldBe JobState.RUNNING
        found(next).state shouldBe JobState.QUEUED

        repeat(3) {
            runner.runOnce()
            j.f.clock.advance(Duration.ofSeconds(30))
        }

        found(job).state shouldBe JobState.FAILED
        found(job).message shouldBe "Infisical refused the login"
        found(next).message shouldBe "Unknown job kind group.restart"
    }

    private fun found(id: UUID): Job = j.jobs.find(id).shouldNotBeNull()
}
