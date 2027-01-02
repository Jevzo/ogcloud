package io.ogwars.cloud.examples.lobby

import io.ogwars.cloud.examples.core.TestDatabase
import io.ogwars.cloud.examples.core.data.Migrations
import io.ogwars.cloud.examples.core.player.Players
import java.time.Clock
import java.util.UUID

/** A database with the network's tables and the lobby's. */
class LobbyTables(
    private val clock: Clock,
) {
    val database = TestDatabase.migrated().also { it.migrate(Migrations("lobby", LobbyPlugin::class.java)) }

    fun player(
        name: String,
        id: UUID = UUID.randomUUID(),
    ): UUID = id.also { database.run { Players(clock).arrived(it, id, name, "p-1", false) }.join() }
}
