package io.ogwars.cloud.examples.lobby

import io.ogwars.cloud.examples.core.TestClock
import io.ogwars.cloud.examples.core.stats.Purse
import io.ogwars.cloud.examples.lobby.reward.Reward
import io.ogwars.cloud.examples.lobby.reward.RewardRules
import io.ogwars.cloud.examples.lobby.reward.Rewards
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant

class RewardsTest {
    private val clock = TestClock(Instant.parse("2026-12-24T18:00:00Z"))
    private val tables = LobbyTables(clock)
    private val database = tables.database
    private val rewards = Rewards(clock, RewardRules(daily = 100, more = 20, longest = 3, monthly = 1_000, vip = 2))
    private val steve = tables.player("Steve")

    private fun take(
        reward: Reward,
        vip: Boolean = false,
    ) = database.run { rewards.take(it, steve, reward, vip) }.join()?.coins

    private fun offer(reward: Reward) =
        database.run { rewards.offers(it, steve, false) }.join().single { it.reward == reward }

    @Test
    fun `a daily reward grows with every day in a row, up to a limit`() {
        val taken =
            List(5) {
                take(Reward.DAILY).also { clock.pass(Duration.ofHours(30)) }
            }
        taken shouldContainExactly listOf(100, 120, 140, 140, 140)
        offer(Reward.DAILY).day shouldBe 6
        database.run { Purse().balance(it, steve) }.join() shouldBe 640
    }

    @Test
    fun `it waits for 24 hours, and a day that was missed starts it over`() {
        take(Reward.DAILY)
        clock.pass(Duration.ofHours(23))
        take(Reward.DAILY) shouldBe null
        offer(Reward.DAILY).run { day to ready } shouldBe (2 to Instant.parse("2026-12-25T18:00:00Z"))
        clock.pass(Duration.ofHours(1))
        take(Reward.DAILY) shouldBe 120
        clock.pass(Duration.ofHours(48))
        offer(Reward.DAILY).run { Triple(day, coins, ready) } shouldBe Triple(1, 100, null)
    }

    @Test
    fun `a monthly reward comes once in each month`() {
        take(Reward.MONTHLY) shouldBe 1_000
        clock.pass(Duration.ofDays(7))
        take(Reward.MONTHLY) shouldBe null
        offer(Reward.MONTHLY).ready shouldBe Instant.parse("2027-01-01T00:00:00Z")
        clock.pass(Duration.ofHours(6))
        take(Reward.MONTHLY) shouldBe 1_000
    }

    @Test
    fun `VIPs get more`() {
        take(Reward.DAILY, vip = true) shouldBe 200
        take(Reward.MONTHLY, vip = true) shouldBe 2_000
    }
}
