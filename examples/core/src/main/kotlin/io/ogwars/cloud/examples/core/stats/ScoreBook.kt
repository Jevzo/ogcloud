package io.ogwars.cloud.examples.core.stats

import io.ogwars.cloud.examples.api.Mode
import io.ogwars.cloud.examples.api.Period
import io.ogwars.cloud.examples.api.Round
import io.ogwars.cloud.examples.api.Standing
import io.ogwars.cloud.examples.core.data.query
import io.ogwars.cloud.examples.core.data.update
import io.ogwars.cloud.examples.core.data.uuid
import java.sql.Connection
import java.time.Clock
import java.time.YearMonth
import java.util.UUID

/** What players did in every mode, for all time and for each month, and who did the most. */
class ScoreBook(
    private val clock: Clock,
    private val purse: Purse,
) {
    fun register(
        connection: Connection,
        mode: Mode,
    ) {
        connection.update(
            """
            INSERT INTO stat_modes (id, title, ranked_by) VALUES (?, ?, ?)
            ON CONFLICT (id) DO UPDATE SET title = excluded.title, ranked_by = excluded.ranked_by
            """,
            mode.id,
            mode.title,
            mode.rankedBy,
        )
        connection.update("DELETE FROM stat_names WHERE mode = ?", mode.id)
        mode.stats.entries.forEachIndexed { position, (stat, title) ->
            connection.update(
                "INSERT INTO stat_names (mode, stat, title, position) VALUES (?, ?, ?, ?)",
                mode.id,
                stat,
                title,
                position,
            )
        }
    }

    fun modes(connection: Connection): List<Mode> =
        connection
            .query(
                """
                SELECT id, stat_modes.title, ranked_by, stat, stat_names.title AS stat_title
                FROM stat_modes JOIN stat_names ON mode = id ORDER BY stat_modes.title, id, position
                """,
            ) {
                listOf("id", "title", "ranked_by", "stat", "stat_title").map(::getString)
            }.groupBy { it.first() }
            .map { (id, rows) -> Mode(id, rows.first()[1], rows.associate { it[3] to it[4] }, rows.first()[2]) }

    /** Saves a round with its coins; players who never were on the network are left out. */
    fun finish(
        connection: Connection,
        round: Round,
    ) {
        val known =
            connection
                .query("SELECT stat FROM stat_names WHERE mode = ?", round.mode) { getString(1) }
                .toSet()
        val unknown =
            round.stats.values
                .flatMap { it.keys }
                .toSet() - known
        require(unknown.isEmpty()) { "The mode ${round.mode} has no $unknown; register it first" }
        val players =
            connection.query(
                "SELECT id FROM players WHERE id = ANY (?) ORDER BY id",
                round.stats.keys,
            ) { uuid("id") }
        for (period in listOf(ALL_TIME, month())) {
            for (player in players) {
                round.stats.getValue(player).toSortedMap().forEach { (stat, amount) ->
                    connection.update(
                        """
                        INSERT INTO stats (mode, period, stat, player, value) VALUES (?, ?, ?, ?, ?)
                        ON CONFLICT (mode, period, stat, player) DO UPDATE SET value = stats.value + excluded.value
                        """,
                        round.mode,
                        period,
                        stat,
                        player,
                        amount,
                    )
                }
            }
        }
        purse.giveAll(connection, round.coins)
    }

    fun of(
        connection: Connection,
        player: UUID,
        mode: String,
        period: Period,
    ): Map<String, Long> =
        connection
            .query(
                "SELECT stat, value FROM stats WHERE mode = ? AND period = ? AND player = ?",
                mode,
                name(period),
                player,
            ) { getString("stat") to getLong("value") }
            .toMap()

    fun top(
        connection: Connection,
        mode: String,
        period: Period,
        limit: Int,
    ): List<Standing> =
        connection.query(
            """
            SELECT rank() OVER (ORDER BY value DESC) AS place, player, name, value
            FROM stats
            JOIN stat_modes ON stat_modes.id = mode AND ranked_by = stat
            JOIN players ON players.id = player
            WHERE mode = ? AND period = ? AND value > 0
            ORDER BY value DESC, lower(name) LIMIT ?
            """,
            mode,
            name(period),
            limit,
        ) { Ranked(getInt("place"), uuid("player"), getString("name"), getLong("value")) }

    /** Forgets months that are over a year old. */
    fun cleanUp(connection: Connection) {
        connection.update("DELETE FROM stats WHERE period <> ? AND period < ?", ALL_TIME, month(MONTHS_KEPT))
    }

    private fun name(period: Period): String =
        when (period) {
            Period.ALL_TIME -> ALL_TIME
            Period.THIS_MONTH -> month()
        }

    private fun month(ago: Long = 0): String = YearMonth.now(clock).minusMonths(ago).toString()

    private data class Ranked(
        override val place: Int,
        override val player: UUID,
        override val name: String,
        override val value: Long,
    ) : Standing

    private companion object {
        const val ALL_TIME = "all"
        const val MONTHS_KEPT = 12L
    }
}
