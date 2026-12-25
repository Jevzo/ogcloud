package io.ogwars.cloud.messaging

import io.ogwars.cloud.domain.problem.PlatformProblem
import io.ogwars.cloud.domain.problem.StandingProblem
import io.ogwars.cloud.domain.store.ProblemStore
import io.kotest.matchers.shouldBe
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

class LostRecordsTest {
    private val now = Instant.parse("2026-12-25T10:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val meters = SimpleMeterRegistry()

    @Test
    fun `a lost record counts and stands as a problem for a day`() {
        val reported = mutableListOf<Pair<StandingProblem, Duration>>()
        val lost = LostRecords(meters, store { problem, keep -> reported += problem to keep }, clock)

        count() shouldBe 0.0
        lost(KafkaTopics.SERVER_COMMAND)

        reported shouldBe
            listOf(
                StandingProblem(PlatformProblem.MESSAGES_LOST, now, KafkaTopics.SERVER_COMMAND) to Duration.ofDays(1),
            )
        count() shouldBe 1.0
    }

    // The error handler would deliver the record again and again otherwise.
    @Test
    fun `a report that fails is left out`() {
        val lost = LostRecords(meters, store { _, _ -> throw IllegalStateException("Valkey is away") }, clock)

        lost(KafkaTopics.CONFIG_CHANGED)

        count() shouldBe 1.0
    }

    private fun count() = meters.find(LostRecords.LOST_METRIC).counter()?.count()

    private fun store(report: (StandingProblem, Duration) -> Unit) =
        object : ProblemStore {
            override fun report(
                problem: PlatformProblem,
                detail: String,
                at: Instant,
                keep: Duration,
            ) = report(StandingProblem(problem, at, detail), keep)

            override fun clear(problem: PlatformProblem) = Unit

            override fun standing(): List<StandingProblem> = emptyList()
        }
}
