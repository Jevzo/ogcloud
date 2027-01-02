package io.ogwars.cloud.examples.core.player

import io.ogwars.cloud.examples.api.Person
import io.ogwars.cloud.examples.api.Profile
import io.ogwars.cloud.examples.core.Reason
import io.ogwars.cloud.examples.core.data.instant
import io.ogwars.cloud.examples.core.data.query
import io.ogwars.cloud.examples.core.data.update
import io.ogwars.cloud.examples.core.data.uuid
import io.ogwars.cloud.examples.core.refuse
import java.sql.Connection
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** What friends may do with a player, each of which they can switch off. */
enum class Switch(
    internal val column: String,
) {
    REQUESTS("friend_requests"),
    MESSAGES("friend_messages"),
    JUMPS("friend_jumps"),
}

/** Who is on the network and where, as the proxies write it down. */
class Players(
    private val clock: Clock,
) {
    /**
     * Notes a player's arrival on [proxyId] and answers whether they were away before. One who may hide stays [hidden]
     * until [hide] says otherwise.
     */
    fun arrived(
        connection: Connection,
        player: UUID,
        name: String,
        proxyId: String,
        hidden: Boolean,
    ): Boolean {
        val now = clock.instant()
        val wasHere =
            connection
                .query(
                    "SELECT present(players, ?) FROM players WHERE id = ? FOR NO KEY UPDATE",
                    now,
                    player,
                ) { getBoolean(1) }
                .firstOrNull() ?: false
        connection.update(
            """
            INSERT INTO players (id, name, first_seen, seen_at, proxy_id, hidden) VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT (id) DO UPDATE
            SET name = excluded.name, seen_at = excluded.seen_at, proxy_id = excluded.proxy_id, server_id = NULL,
                hidden = excluded.hidden
            """,
            player,
            name,
            now,
            now,
            proxyId,
            hidden,
        )
        return !wasHere
    }

    /** Notes the server a player is on now. */
    fun moved(
        connection: Connection,
        player: UUID,
        proxyId: String,
        serverId: String,
    ) {
        connection.update("UPDATE players SET server_id = ? WHERE id = ? AND proxy_id = ?", serverId, player, proxyId)
    }

    /** Signs a player off, unless another proxy has them already, and answers whether it did. */
    fun left(
        connection: Connection,
        player: UUID,
        proxyId: String,
    ): Boolean {
        val now = clock.instant()
        return connection.update(
            "UPDATE players SET $PLAYED, seen_at = ?, proxy_id = NULL, server_id = NULL WHERE id = ? AND proxy_id = ?",
            now,
            now,
            player,
            proxyId,
        ) > 0
    }

    /**
     * Keeps the players who are still on [proxyId] online, each on the server they are on now, and adds to their playtime.
     * Answers who of them is known to be here: whoever is missing never [arrived], as while the database was away.
     */
    fun stillHere(
        connection: Connection,
        players: Map<UUID, String?>,
        proxyId: String,
    ): Set<UUID> {
        val now = clock.instant()
        return connection
            .query(
                """
            WITH here AS (
                SELECT id AS here, server
                FROM players JOIN unnest(?, ?) AS word (player, server) ON player = id
                WHERE proxy_id = ? ORDER BY id FOR NO KEY UPDATE OF players
            )
            UPDATE players SET $PLAYED, seen_at = ?, server_id = server FROM here WHERE id = here RETURNING id
            """,
                players.keys,
                players.values.toTypedArray(),
                proxyId,
                now,
                now,
            ) { uuid("id") }
            .toSet()
    }

    /** Hides a moderator from their friends or shows them again; answers whether that is new. */
    fun hide(
        connection: Connection,
        player: UUID,
        hidden: Boolean,
    ): Boolean =
        connection.update("UPDATE players SET hidden = ? WHERE id = ? AND hidden <> ?", hidden, player, hidden) > 0

    /** Whoever goes by [name], the one seen last if it changed hands. */
    fun named(
        connection: Connection,
        name: String,
    ): Person =
        connection
            .query(
                "SELECT ${person("players")} FROM players WHERE lower(name) = lower(?) ORDER BY seen_at DESC LIMIT 1",
                clock.instant(),
                name,
            ) { person() }
            .firstOrNull() ?: refuse(Reason.UNKNOWN_PLAYER)

    fun known(
        connection: Connection,
        player: UUID,
    ): Person =
        connection
            .query("SELECT ${person("players")} FROM players WHERE id = ?", clock.instant(), player) { person() }
            .firstOrNull() ?: refuse(Reason.UNKNOWN_PLAYER)

    fun switches(
        connection: Connection,
        player: UUID,
    ): Map<Switch, Boolean> =
        connection
            .query("SELECT friend_requests, friend_messages, friend_jumps FROM players WHERE id = ?", player) {
                Switch.entries.associateWith { getBoolean(it.column) }
            }.firstOrNull() ?: refuse(Reason.UNKNOWN_PLAYER)

    /** Turns a switch over and answers how it stands now. */
    fun toggle(
        connection: Connection,
        player: UUID,
        switch: Switch,
    ): Boolean =
        connection
            .query(
                "UPDATE players SET ${switch.column} = NOT ${switch.column} WHERE id = ? RETURNING ${switch.column}",
                player,
            ) { getBoolean(1) }
            .firstOrNull() ?: refuse(Reason.UNKNOWN_PLAYER)

    fun profiles(
        connection: Connection,
        players: Collection<UUID>,
    ): Map<UUID, Profile> =
        connection
            .query(
                """
                SELECT me.id, me.name, me.coins, me.playtime_ms, me.first_seen,
                       count(other) AS friends, count(other) FILTER (WHERE online(other, ?)) AS friends_online
                FROM players me
                LEFT JOIN friendships ON friendships.player = me.id
                LEFT JOIN players other ON other.id = friendships.friend
                WHERE me.id = ANY (?)
                GROUP BY me.id
                """,
                clock.instant(),
                players,
            ) {
                uuid("id") to
                    PlayerProfile(
                        getString("name"),
                        getLong("coins"),
                        Duration.ofMillis(getLong("playtime_ms")),
                        instant("first_seen"),
                        getInt("friends"),
                        getInt("friends_online"),
                    )
            }.toMap()

    private data class PlayerProfile(
        override val name: String,
        override val coins: Long,
        override val playtime: Duration,
        override val firstSeen: Instant,
        override val friends: Int,
        override val friendsOnline: Int,
    ) : Profile

    private companion object {
        /** What a player was here since the last word of them, in milliseconds; a gap of their proxy does not count. */
        const val PLAYED =
            "playtime_ms = playtime_ms + least(extract(epoch FROM ? - seen_at) * 1000, 180000)::bigint"
    }
}
