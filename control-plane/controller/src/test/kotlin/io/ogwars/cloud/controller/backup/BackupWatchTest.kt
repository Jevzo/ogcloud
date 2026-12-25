package io.ogwars.cloud.controller.backup

import io.ogwars.cloud.controller.config.BackupProperties
import io.ogwars.cloud.controller.lifecycle.LifecycleFixture
import io.ogwars.cloud.domain.problem.PlatformProblem
import io.kotest.matchers.shouldBe
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Test
import java.time.Duration

class BackupWatchTest {
    private val f = LifecycleFixture(emptyList())
    private val meters = SimpleMeterRegistry()
    private var report = fresh()
    private val watch =
        BackupWatch({ report }, BackupProperties(enabled = true), f.problems, f.clock, meters)

    @Test
    fun `recent backups are no problem, and neither is a failure before the last good one`() {
        val now = f.clock.instant()
        report = BackupReport(null, Attempts(now, now.minusSeconds(60)), Attempts(now, now.minusSeconds(60)), null)

        watch.runOnce()

        f.problems.standing() shouldBe emptyList()
        gauges() shouldBe listOf(0.0, 0.0, 0.0, 0.0)
    }

    @Test
    fun `backups that stay away and a log that is not archived stand until they are back`() {
        val savedAt = f.clock.instant()
        f.clock.advance(Duration.ofDays(3))
        report = BackupReport("AccessDenied", Attempts(savedAt, null), Attempts(savedAt, null), null)
        watch.runOnce()

        standing() shouldBe
            mapOf(
                PlatformProblem.LOG_NOT_ARCHIVED to "AccessDenied",
                PlatformProblem.DATABASE_NOT_BACKED_UP to savedAt.toString(),
                PlatformProblem.TEMPLATES_NOT_BACKED_UP to savedAt.toString(),
            )
        gauges() shouldBe listOf(1.0, 1.0, 1.0, 0.0)

        report = fresh()
        watch.runOnce()

        f.problems.standing() shouldBe emptyList()
        gauges() shouldBe listOf(0.0, 0.0, 0.0, 0.0)
    }

    @Test
    fun `a failed backup stands at once, however recent the last good one is`() {
        val now = f.clock.instant()
        report = BackupReport(null, Attempts(now, now.plusSeconds(60)), Attempts(now, null), null)

        watch.runOnce()

        standing() shouldBe mapOf(PlatformProblem.DATABASE_NOT_BACKED_UP to now.toString())
    }

    @Test
    fun `archives that are gone stand for days, whatever later copies say`() {
        val goneAt = f.clock.instant()
        f.clock.advance(Duration.ofHours(1))
        report = fresh().copy(templatesGoneAt = goneAt)
        watch.runOnce()
        standing() shouldBe mapOf(PlatformProblem.TEMPLATES_GONE to goneAt.toString())

        f.clock.advance(Duration.ofDays(3))
        report = fresh().copy(templatesGoneAt = goneAt)
        watch.runOnce()

        f.problems.standing() shouldBe emptyList()
    }

    @Test
    fun `a replica that no longer leads reports nothing`() {
        report = fresh().copy(logFailure = "AccessDenied")
        watch.runOnce()

        watch.stopLeading()

        gauges() shouldBe listOf(0.0, 0.0, 0.0, 0.0)
    }

    private fun fresh() =
        BackupReport(null, Attempts(f.clock.instant(), null), Attempts(f.clock.instant(), null), templatesGoneAt = null)

    private fun standing() = f.problems.standing().associate { it.problem to it.detail }

    /** In the order of [PlatformProblem]. */
    private fun gauges(): List<Double> =
        PlatformProblem.entries.mapNotNull {
            meters
                .find("ogcloud.controller.backup.problem")
                .tag("problem", it.name)
                .gauge()
                ?.value()
        }
}
