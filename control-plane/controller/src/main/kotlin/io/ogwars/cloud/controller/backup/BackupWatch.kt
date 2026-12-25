package io.ogwars.cloud.controller.backup

import io.ogwars.cloud.controller.config.BackupProperties
import io.ogwars.cloud.controller.leader.LeaderLoop
import io.ogwars.cloud.controller.leader.LeaderService
import io.ogwars.cloud.domain.problem.PlatformProblem
import io.ogwars.cloud.domain.store.ProblemStore
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

/** Tells the dashboard and Prometheus when backups fail or stay away (D-0336), which nobody notices until a restore. */
@Component
@ConditionalOnProperty("ogcloud.controller.backups.enabled")
class BackupWatch(
    private val reports: BackupReports,
    private val properties: BackupProperties,
    private val problems: ProblemStore,
    private val clock: Clock,
    meters: MeterRegistry,
) : LeaderLoop,
    LeaderService {
    private val standing =
        listOf(
            PlatformProblem.LOG_NOT_ARCHIVED,
            PlatformProblem.DATABASE_NOT_BACKED_UP,
            PlatformProblem.TEMPLATES_NOT_BACKED_UP,
            PlatformProblem.TEMPLATES_GONE,
        ).associateWith { AtomicBoolean() }

    init {
        standing.forEach { (problem, stands) ->
            Gauge
                .builder(PROBLEM_METRIC, stands) { if (it.get()) 1.0 else 0.0 }
                .tag("problem", problem.name)
                .register(meters)
        }
    }

    override val name = "backup-watch"
    override val interval: Duration = Duration.ofMinutes(5)

    override fun startLeading() = Unit

    // Only the leader looks, so what this replica saw last says nothing any more.
    override fun stopLeading() = standing.values.forEach { it.set(false) }

    override fun runOnce() {
        val report = reports.read()
        update(PlatformProblem.LOG_NOT_ARCHIVED, report.logFailure)
        update(PlatformProblem.DATABASE_NOT_BACKED_UP, notSavedSince(report.database, properties.databaseMaxAge))
        update(PlatformProblem.TEMPLATES_NOT_BACKED_UP, notSavedSince(report.templates, properties.templatesMaxAge))
        // The next copy succeeds with what is there by then, so its success says nothing about the loss.
        update(PlatformProblem.TEMPLATES_GONE, report.templatesGoneAt?.takeIf { age(it) < GONE_SHOWN }?.toString())
    }

    /** When something was last saved, if a later attempt failed or that is too long ago. */
    private fun notSavedSince(
        attempts: Attempts,
        maxAge: Duration,
    ): String? {
        val failed = attempts.failedAt?.isAfter(attempts.savedAt) == true
        return attempts.savedAt.takeIf { failed || age(it) > maxAge }?.toString()
    }

    private fun age(at: Instant) = Duration.between(at, clock.instant())

    /** [problem] stands while it has a [detail]. */
    private fun update(
        problem: PlatformProblem,
        detail: String?,
    ) {
        standing.getValue(problem).set(detail != null)
        if (detail == null) {
            problems.clear(problem)
        } else {
            problems.report(problem, detail, clock.instant(), interval.multipliedBy(MISSED_LOOKS))
        }
    }

    private companion object {
        const val PROBLEM_METRIC = "ogcloud.controller.backup.problem"

        /** A new leader takes over well within this, so a problem does not come and go with one. */
        const val MISSED_LOOKS = 3L

        val GONE_SHOWN: Duration = Duration.ofDays(3)
    }
}
