package io.ogwars.cloud.examples.lobby.cosmetic

import io.ogwars.cloud.examples.core.data.query
import io.ogwars.cloud.examples.core.data.update
import io.ogwars.cloud.examples.core.stats.Purse
import java.sql.Connection
import java.util.UUID

/** What a player bought, and the one of each kind they wear. */
internal data class Closet(
    val owned: Set<String> = emptySet(),
    val worn: Map<String, String> = emptyMap(),
)

/** Everybody's cosmetics, the same in every lobby. */
internal class Wardrobe(
    private val purse: Purse = Purse(),
) {
    fun of(
        connection: Connection,
        player: UUID,
    ) = Closet(
        connection
            .query("SELECT cosmetic FROM cosmetics_owned WHERE player = ?", player) { getString(1) }
            .toSet(),
        connection
            .query(
                "SELECT kind, cosmetic FROM cosmetics_worn WHERE player = ?",
                player,
            ) { getString(1) to getString(2) }
            .toMap(),
    )

    /** Takes the coins and hands over the cosmetic, or does neither and answers false. One that is owned costs nothing. */
    fun buy(
        connection: Connection,
        player: UUID,
        cosmetic: Cosmetic,
    ): Boolean {
        val isNew =
            connection.update(
                "INSERT INTO cosmetics_owned (player, cosmetic) VALUES (?, ?) ON CONFLICT DO NOTHING",
                player,
                cosmetic.id,
            ) > 0
        if (!isNew || cosmetic.price == 0L || purse.take(connection, player, cosmetic.price)) return true
        connection.update("DELETE FROM cosmetics_owned WHERE player = ? AND cosmetic = ?", player, cosmetic.id)
        return false
    }

    /** Puts on [cosmetic] in place of the last one of its [kind], or takes that off. */
    fun wear(
        connection: Connection,
        player: UUID,
        kind: Kind,
        cosmetic: Cosmetic?,
    ) {
        if (cosmetic == null) {
            connection.update("DELETE FROM cosmetics_worn WHERE player = ? AND kind = ?", player, kind.key)
        } else {
            connection.update(
                """
                INSERT INTO cosmetics_worn (player, kind, cosmetic) VALUES (?, ?, ?)
                ON CONFLICT (player, kind) DO UPDATE SET cosmetic = excluded.cosmetic
                """,
                player,
                kind.key,
                cosmetic.id,
            )
        }
    }
}
