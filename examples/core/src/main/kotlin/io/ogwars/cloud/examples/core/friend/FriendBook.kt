package io.ogwars.cloud.examples.core.friend

import io.ogwars.cloud.examples.api.Person
import io.ogwars.cloud.examples.core.Reason
import io.ogwars.cloud.examples.core.data.query
import io.ogwars.cloud.examples.core.data.update
import io.ogwars.cloud.examples.core.data.uuid
import io.ogwars.cloud.examples.core.player.person
import io.ogwars.cloud.examples.core.refuse
import java.sql.Connection
import java.time.Clock
import java.time.Duration
import java.util.UUID

/** Who is friends with whom, and who asked. Its limits hold however many proxies ask at once. */
class FriendBook(
    private val clock: Clock,
) {
    /** Asks [friend], and answers true when they had asked already, so that both are friends now. */
    fun ask(
        connection: Connection,
        player: UUID,
        friend: UUID,
    ): Boolean {
        if (player == friend) refuse(Reason.YOURSELF)
        lock(connection, player, friend)
        if (areFriends(connection, player, friend)) refuse(Reason.ALREADY_FRIENDS)
        if (forget(connection, friend, player)) {
            befriend(connection, player, friend)
            return true
        }
        val open = "SELECT count(*) FROM friend_requests WHERE sender = ?"
        if (connection.query(open, player) { getInt(1) }.single() >= MAX_REQUESTS) refuse(Reason.TOO_MANY_REQUESTS)
        if (!takesRequests(connection, friend)) refuse(Reason.TAKES_NO_REQUESTS)
        checkRoom(connection, player, Reason.YOUR_FRIENDS_FULL)
        val asked =
            connection.update(
                "INSERT INTO friend_requests (sender, receiver, sent_at) VALUES (?, ?, ?) ON CONFLICT DO NOTHING",
                player,
                friend,
                clock.instant(),
            )
        if (asked == 0) refuse(Reason.ALREADY_ASKED)
        return false
    }

    /** Takes the request [friend] sent. */
    fun accept(
        connection: Connection,
        player: UUID,
        friend: UUID,
    ) {
        lock(connection, player, friend)
        if (!forget(connection, friend, player)) refuse(Reason.NO_REQUEST)
        befriend(connection, player, friend)
    }

    fun deny(
        connection: Connection,
        player: UUID,
        friend: UUID,
    ) {
        if (!forget(connection, friend, player)) refuse(Reason.NO_REQUEST)
    }

    /** Ends a friendship, or takes back a request that nobody answered yet. */
    fun remove(
        connection: Connection,
        player: UUID,
        friend: UUID,
    ) {
        val ended =
            connection.update(
                "DELETE FROM friendships WHERE (player, friend) IN ((?, ?), (?, ?))",
                player,
                friend,
                friend,
                player,
            )
        if (ended == 0 && !forget(connection, player, friend)) refuse(Reason.NOT_FRIENDS)
    }

    fun areFriends(
        connection: Connection,
        player: UUID,
        friend: UUID,
    ): Boolean =
        connection.query("SELECT 1 FROM friendships WHERE player = ? AND friend = ?", player, friend) {}.isNotEmpty()

    /** A player's friends, those who are online first, then by name. */
    fun of(
        connection: Connection,
        player: UUID,
    ): List<Person> =
        connection.query(
            """
            SELECT ${person("other")}
            FROM friendships JOIN players other ON other.id = friendships.friend
            WHERE friendships.player = ?
            ORDER BY online DESC, lower(other.name)
            """,
            clock.instant(),
            player,
        ) { person() }

    /** Who asked a player, the newest first. */
    fun requests(
        connection: Connection,
        player: UUID,
    ): List<Person> =
        connection.query(
            """
            SELECT ${person("other")}
            FROM friend_requests JOIN players other ON other.id = friend_requests.sender
            WHERE friend_requests.receiver = ?
            ORDER BY friend_requests.sent_at DESC
            """,
            clock.instant(),
            player,
        ) { person() }

    /** The friends who want to hear that a player came or went, and are there to. */
    fun listeners(
        connection: Connection,
        player: UUID,
    ): List<UUID> =
        connection.query(
            """
            SELECT other.id
            FROM friendships JOIN players other ON other.id = friendships.friend
            WHERE friendships.player = ? AND other.friend_messages AND present(other, ?)
            """,
            player,
            clock.instant(),
        ) { uuid("id") }

    /** Forgets requests nobody answered for a month. */
    fun cleanUp(connection: Connection) {
        connection.update("DELETE FROM friend_requests WHERE sent_at < ?", clock.instant() - REQUESTS_LAST)
    }

    /** Both players' rows, always in the same order, so that two proxies never wait for each other. */
    private fun lock(
        connection: Connection,
        player: UUID,
        friend: UUID,
    ) {
        val both = setOf(player, friend)
        val known = connection.query("SELECT id FROM players WHERE id = ANY (?) ORDER BY id FOR NO KEY UPDATE", both) {}
        if (known.size < both.size) refuse(Reason.UNKNOWN_PLAYER)
    }

    private fun befriend(
        connection: Connection,
        player: UUID,
        friend: UUID,
    ) {
        checkRoom(connection, player, Reason.YOUR_FRIENDS_FULL)
        checkRoom(connection, friend, Reason.THEIR_FRIENDS_FULL)
        val now = clock.instant()
        connection.update(
            "INSERT INTO friendships (player, friend, since) VALUES (?, ?, ?), (?, ?, ?)",
            player,
            friend,
            now,
            friend,
            player,
            now,
        )
    }

    private fun checkRoom(
        connection: Connection,
        player: UUID,
        full: Reason,
    ) {
        val friends =
            connection
                .query(
                    "SELECT count(*) FROM friendships WHERE player = ?",
                    player,
                ) { getInt(1) }
                .single()
        if (friends >= MAX_FRIENDS) refuse(full)
    }

    private fun takesRequests(
        connection: Connection,
        player: UUID,
    ): Boolean = connection.query("SELECT friend_requests FROM players WHERE id = ?", player) { getBoolean(1) }.single()

    private fun forget(
        connection: Connection,
        sender: UUID,
        receiver: UUID,
    ): Boolean =
        connection.update("DELETE FROM friend_requests WHERE sender = ? AND receiver = ?", sender, receiver) > 0

    companion object {
        const val MAX_FRIENDS = 255

        /** So that nobody asks the whole network. */
        const val MAX_REQUESTS = 50
        private val REQUESTS_LAST: Duration = Duration.ofDays(30)
    }
}
