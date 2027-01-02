package io.ogwars.cloud.examples.core.stats

import io.ogwars.cloud.examples.core.Reason
import io.ogwars.cloud.examples.core.data.query
import io.ogwars.cloud.examples.core.data.update
import io.ogwars.cloud.examples.core.data.uuid
import io.ogwars.cloud.examples.core.refuse
import java.sql.Connection
import java.util.UUID

/** Everybody's coins. Nobody can have less than none. */
class Purse {
    fun balance(
        connection: Connection,
        player: UUID,
    ): Long = connection.query("SELECT coins FROM players WHERE id = ?", player) { getLong(1) }.known()

    fun give(
        connection: Connection,
        player: UUID,
        amount: Long,
    ): Long {
        require(amount > 0) { "Give more than 0 coins, not $amount" }
        return connection
            .query("UPDATE players SET coins = coins + ? WHERE id = ? RETURNING coins", amount, player) { getLong(1) }
            .known()
    }

    /** Takes nothing and answers false when the player has less than [amount]. */
    fun take(
        connection: Connection,
        player: UUID,
        amount: Long,
    ): Boolean {
        require(amount > 0) { "Take more than 0 coins, not $amount" }
        val taken =
            connection.update(
                "UPDATE players SET coins = coins - ? WHERE id = ? AND coins >= ?",
                amount,
                player,
                amount,
            )
        if (taken == 0) balance(connection, player)
        return taken > 0
    }

    fun set(
        connection: Connection,
        player: UUID,
        amount: Long,
    ) {
        require(amount >= 0) { "Nobody can have $amount coins" }
        if (connection.update("UPDATE players SET coins = ? WHERE id = ?", amount, player) == 0) {
            refuse(Reason.UNKNOWN_PLAYER)
        }
    }

    /** What everybody earned at once, in the order of their ids, so that two rounds never wait for each other. */
    internal fun giveAll(
        connection: Connection,
        coins: Map<UUID, Long>,
    ) {
        connection
            .query("SELECT id FROM players WHERE id = ANY (?) ORDER BY id FOR NO KEY UPDATE", coins.keys) {
                uuid("id")
            }.forEach { connection.update("UPDATE players SET coins = coins + ? WHERE id = ?", coins.getValue(it), it) }
    }

    private fun List<Long>.known(): Long = firstOrNull() ?: refuse(Reason.UNKNOWN_PLAYER)
}
