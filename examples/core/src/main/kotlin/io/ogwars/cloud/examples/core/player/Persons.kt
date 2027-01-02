package io.ogwars.cloud.examples.core.player

import io.ogwars.cloud.examples.api.Person
import io.ogwars.cloud.examples.core.data.uuid
import java.sql.ResultSet
import java.util.Optional
import java.util.UUID

data class Somebody(
    override val id: UUID,
    override val name: String,
    override val online: Boolean,
    override val serverId: Optional<String>,
) : Person

/** The columns [person] reads, of the table or alias [players]; their one question mark is the time. */
internal fun person(players: String) = "$players.id, $players.name, online($players, ?) AS online, $players.server_id"

internal fun ResultSet.person(): Person {
    val online = getBoolean("online")
    return Somebody(
        uuid("id"),
        getString("name"),
        online,
        Optional.ofNullable(getString("server_id")?.takeIf { online }),
    )
}
