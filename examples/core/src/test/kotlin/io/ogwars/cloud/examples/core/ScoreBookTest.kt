package io.ogwars.cloud.examples.core

import io.ogwars.cloud.examples.api.Mode
import io.ogwars.cloud.examples.api.Period.ALL_TIME
import io.ogwars.cloud.examples.api.Period.THIS_MONTH
import io.ogwars.cloud.examples.api.Round
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.maps.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.UUID

class ScoreBookTest {
    private val network = TestNetwork()
    private val scores = network.scores
    private val purse = network.purse
    private val steve = network.joined("Steve")
    private val alex = network.joined("Alex")
    private val bedwars = Mode("bedwars", "BedWars", mapOf("wins" to "Wins", "kills" to "Kills"), "wins")

    init {
        network.run { scores.register(it, bedwars) }
    }

    private fun finish(round: Round) = network.run { scores.finish(it, round) }

    private fun top(period: io.ogwars.cloud.examples.api.Period = ALL_TIME) =
        network.run { scores.top(it, "bedwars", period, 10) }.map { Triple(it.place, it.name, it.value) }

    @Test
    fun `a round adds to all time and to its month`() {
        finish(
            Round("bedwars")
                .count(steve, "kills", 3)
                .count(steve, "kills", 2)
                .count(steve, "wins", 1)
                .earn(steve, 50),
        )
        network.clock.pass(Duration.ofDays(10))
        finish(Round("bedwars").count(steve, "kills", 4))

        network.run { scores.of(it, steve, "bedwars", ALL_TIME) } shouldContainExactly
            mapOf("kills" to 9L, "wins" to 1L)
        network.run { scores.of(it, steve, "bedwars", THIS_MONTH) } shouldContainExactly mapOf("kills" to 4L)
        network.run { purse.balance(it, steve) } shouldBe 50
    }

    @Test
    fun `the board ranks by the mode's own stat, and equals share a place`() {
        val rita = network.joined("Rita")
        finish(
            Round(
                "bedwars",
            ).count(steve, "wins", 2).count(alex, "wins", 2).count(rita, "wins", 1).count(rita, "kills", 99),
        )
        finish(Round("bedwars").count(network.joined("Never"), "wins", 0))
        top() shouldBe listOf(Triple(1, "Alex", 2L), Triple(1, "Steve", 2L), Triple(3, "Rita", 1L))
        network.clock.pass(Duration.ofDays(10))
        top(THIS_MONTH) shouldBe emptyList()
    }

    @Test
    fun `a round with a stat nobody registered saves nothing`() {
        shouldThrow<IllegalArgumentException> {
            finish(Round("bedwars").count(steve, "wins", 1).count(steve, "beds", 1).earn(steve, 50))
        }
        network.run { scores.of(it, steve, "bedwars", ALL_TIME) } shouldBe emptyMap()
        network.run { purse.balance(it, steve) } shouldBe 0
    }

    @Test
    fun `strangers to the network are left out of a round`() {
        finish(Round("bedwars").count(UUID.randomUUID(), "wins", 1).earn(UUID.randomUUID(), 5).earn(steve, 5))
        top() shouldBe emptyList()
        network.run { purse.balance(it, steve) } shouldBe 5
    }

    @Test
    fun `a mode can change its stats and keeps what players did`() {
        finish(Round("bedwars").count(steve, "kills", 3))
        network.run { scores.register(it, Mode("bedwars", "Bed Wars", mapOf("kills" to "Kills"), "kills")) }
        with(network.run(scores::modes).single()) { listOf(title, stats, rankedBy) } shouldBe
            listOf("Bed Wars", mapOf("kills" to "Kills"), "kills")
        top() shouldBe listOf(Triple(1, "Steve", 3L))
    }

    @Test
    fun `months go after a year, all time stays`() {
        finish(Round("bedwars").count(steve, "wins", 1))
        network.clock.pass(Duration.ofDays(367))
        network.run(scores::cleanUp)
        network.run { scores.of(it, steve, "bedwars", THIS_MONTH) } shouldBe emptyMap()
        network.clock.pass(Duration.ofDays(-367))
        network.run { scores.of(it, steve, "bedwars", THIS_MONTH) }.size shouldBe 1

        network.clock.pass(Duration.ofDays(400))
        network.run(scores::cleanUp)
        network.clock.pass(Duration.ofDays(-400))
        network.run { scores.of(it, steve, "bedwars", THIS_MONTH) } shouldBe emptyMap()
        top() shouldBe listOf(Triple(1, "Steve", 1L))
    }

    @Test
    fun `nobody spends more than they have`() {
        network.run { purse.give(it, steve, 100) } shouldBe 100
        network.run { purse.take(it, steve, 70) } shouldBe true
        network.run { purse.take(it, steve, 70) } shouldBe false
        network.run { purse.balance(it, steve) } shouldBe 30
        network.run { purse.set(it, steve, 5) }
        network.run { purse.balance(it, steve) } shouldBe 5

        network.refused(Reason.UNKNOWN_PLAYER) { purse.take(it, UUID.randomUUID(), 1) }
        network.refused(Reason.UNKNOWN_PLAYER) { purse.give(it, UUID.randomUUID(), 1) }
        network.refused(Reason.UNKNOWN_PLAYER) { purse.set(it, UUID.randomUUID(), 1) }
        shouldThrow<IllegalArgumentException> { network.run { purse.give(it, steve, -5) } }
    }
}
