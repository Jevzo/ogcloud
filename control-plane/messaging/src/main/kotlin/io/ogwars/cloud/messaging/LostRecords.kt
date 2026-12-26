package io.ogwars.cloud.messaging

import io.ogwars.cloud.domain.problem.PlatformProblem
import io.ogwars.cloud.domain.store.ProblemStore
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Duration

/** Counts the records listeners give up on and tells the dashboard for a day (D-0336). */
internal class LostRecords(
    meters: MeterRegistry?,
    private val problems: ProblemStore?,
    private val clock: Clock,
) : (String) -> Unit {
    private val log = LoggerFactory.getLogger(javaClass)

    // There from the start: Prometheus sees no rise in a counter that begins at 1.
    private val lost = meters?.let { Counter.builder(LOST_METRIC).register(it) }

    // The record is dealt with already, so nothing here may fail its delivery.
    override fun invoke(topic: String) {
        lost?.increment()
        try {
            problems?.report(PlatformProblem.MESSAGES_LOST, topic, clock.instant(), SHOWN)
        } catch (e: Exception) {
            log.warn("Could not report the record lost on {}", topic, e)
        }
    }

    companion object {
        const val LOST_METRIC = "ogcloud.messaging.lost.records"
        private val SHOWN: Duration = Duration.ofDays(1)
    }
}
