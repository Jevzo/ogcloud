package io.ogwars.cloud.examples.lobby.reward

import io.ogwars.cloud.examples.core.data.instant
import io.ogwars.cloud.examples.core.data.query
import io.ogwars.cloud.examples.core.data.update
import io.ogwars.cloud.examples.core.stats.Purse
import io.ogwars.cloud.examples.lobby.know
import java.sql.Connection
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.YearMonth
import java.util.UUID

internal enum class Reward {
    DAILY,
    MONTHLY,
}

/** How many coins there are for coming back. */
internal data class RewardRules(
    val daily: Long,
    /** More for each day in a row, up to the [longest]. */
    val more: Long,
    val longest: Int,
    val monthly: Long,
    /** VIPs get this many times as much. */
    val vip: Int,
) {
    fun coins(
        reward: Reward,
        day: Int,
        isVip: Boolean,
    ): Long {
        val coins = if (reward == Reward.MONTHLY) monthly else daily + more * (minOf(day, longest) - 1)
        return if (isVip) coins * vip else coins
    }
}

/** What waits for a player: [coins], now or from [ready] on. */
internal data class Offer(
    val reward: Reward,
    val coins: Long,
    /** The day in a row that the next daily one is. */
    val day: Int,
    /** Null while it can be taken. */
    val ready: Instant?,
)

/** A daily reward every 24 hours, worth more with each day in a row, and a monthly one for each month. */
internal class Rewards(
    private val clock: Clock,
    private val rules: RewardRules,
    private val purse: Purse = Purse(),
) {
    fun offers(
        connection: Connection,
        player: UUID,
        isVip: Boolean,
    ): List<Offer> {
        val taken = taken(connection, player, "")
        return Reward.entries.map { offer(it, taken, isVip) }
    }

    /** Gives the coins and answers what was taken, or null when it is too early. */
    fun take(
        connection: Connection,
        player: UUID,
        reward: Reward,
        isVip: Boolean,
    ): Offer? {
        connection.know(player)
        // Two lobbies never give the same one twice.
        val offer = offer(reward, taken(connection, player, "FOR UPDATE"), isVip)
        if (offer.ready != null) return null
        when (reward) {
            Reward.DAILY -> {
                connection.update(
                    "UPDATE lobby_players SET daily_at = ?, streak = ? WHERE player = ?",
                    clock.instant(),
                    offer.day,
                    player,
                )
            }

            Reward.MONTHLY -> {
                connection.update("UPDATE lobby_players SET monthly_at = ? WHERE player = ?", clock.instant(), player)
            }
        }
        if (offer.coins > 0) purse.give(connection, player, offer.coins)
        return offer
    }

    private fun offer(
        reward: Reward,
        taken: Taken,
        isVip: Boolean,
    ): Offer {
        val now = clock.instant()
        val ready = if (reward == Reward.DAILY) taken.daily?.plus(DAY) else taken.monthly?.let(::nextMonth)
        // Whoever lets a whole day pass starts over.
        val inARow = taken.daily != null && now < taken.daily + DAY + DAY
        val day = if (inARow) taken.streak + 1 else 1
        return Offer(reward, rules.coins(reward, day, isVip), day, ready?.takeIf { it > now })
    }

    private fun nextMonth(after: Instant): Instant =
        YearMonth
            .from(after.atZone(clock.zone))
            .plusMonths(1)
            .atDay(1)
            .atStartOfDay(clock.zone)
            .toInstant()

    private fun taken(
        connection: Connection,
        player: UUID,
        lock: String,
    ): Taken =
        connection
            .query("SELECT daily_at, streak, monthly_at FROM lobby_players WHERE player = ? $lock", player) {
                Taken(
                    getObject("daily_at")?.let { instant("daily_at") },
                    getInt("streak"),
                    getObject("monthly_at")?.let { instant("monthly_at") },
                )
            }.firstOrNull() ?: Taken(null, 0, null)

    private class Taken(
        val daily: Instant?,
        val streak: Int,
        val monthly: Instant?,
    )

    private companion object {
        val DAY: Duration = Duration.ofDays(1)
    }
}
