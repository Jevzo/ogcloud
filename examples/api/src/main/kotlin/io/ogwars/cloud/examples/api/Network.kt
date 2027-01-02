package io.ogwars.cloud.examples.api

import java.util.UUID
import javax.sql.DataSource

/**
 * What the Network plugin offers to the other plugins of a server, through Bukkit's services:
 * `getServer().getServicesManager().load(Network.class)`. Every future completes off the server thread.
 */
interface Network {
    val coins: Coins

    val stats: Stats

    val friends: Friends

    val parties: Parties

    val profiles: Profiles

    /** The network's own database, for the tables of your plugin. Waiting for it on the server thread stops the game. */
    val database: DataSource

    /**
     * Has the proxy run `friend ...` or `party ...` for a player, as if they had typed it, so that a menu follows the same
     * rules and answers as the command. Nothing happens when they have left.
     */
    fun run(
        player: UUID,
        command: String,
    )
}
