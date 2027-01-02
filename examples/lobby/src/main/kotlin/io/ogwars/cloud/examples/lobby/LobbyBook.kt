package io.ogwars.cloud.examples.lobby

import io.ogwars.cloud.examples.core.data.query
import io.ogwars.cloud.examples.core.data.update
import io.ogwars.cloud.examples.lobby.look.Shown
import java.sql.Connection
import java.util.UUID

/** What a player chose in any lobby before. */
internal data class Choices(
    val shown: Shown = Shown.EVERYBODY,
    val snow: Boolean = true,
)

/** The choices players make in the lobby, kept for the next one they come to. */
internal class LobbyBook {
    fun choices(
        connection: Connection,
        player: UUID,
    ): Choices =
        connection
            .query("SELECT shown, snow FROM lobby_players WHERE player = ?", player) {
                Choices(Shown.named(getString("shown")), getBoolean("snow"))
            }.firstOrNull() ?: Choices()

    fun choose(
        connection: Connection,
        player: UUID,
        choices: Choices,
    ) {
        connection.know(player)
        connection.update(
            "UPDATE lobby_players SET shown = ?, snow = ? WHERE player = ?",
            choices.shown.name,
            choices.snow,
            player,
        )
    }
}

/** Gives a player of the network their row in `lobby_players`, unless they have one. */
internal fun Connection.know(player: UUID) {
    update("INSERT INTO lobby_players (player) SELECT id FROM players WHERE id = ? ON CONFLICT DO NOTHING", player)
}
