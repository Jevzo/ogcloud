package io.ogwars.cloud.examples.core.party

import io.ogwars.cloud.examples.api.Party
import io.ogwars.cloud.examples.api.Person
import io.ogwars.cloud.examples.core.Reason
import io.ogwars.cloud.examples.core.data.query
import io.ogwars.cloud.examples.core.data.update
import io.ogwars.cloud.examples.core.data.uuid
import io.ogwars.cloud.examples.core.friend.FriendBook
import io.ogwars.cloud.examples.core.player.person
import io.ogwars.cloud.examples.core.refuse
import java.sql.Connection
import java.time.Clock
import java.time.Duration
import java.util.Optional
import java.util.UUID
import java.util.random.RandomGenerator

/** Somebody who is no longer in a party: how it was with them, and what is left of it, if anybody. */
data class Parting(
    val before: Party,
    val gone: Person,
    val after: Party?,
)

/** Who plays with whom. Whatever changes a party first locks it, so its size and its one owner hold on many proxies. */
class PartyBook(
    private val clock: Clock,
    private val friends: FriendBook,
    private val newId: () -> UUID,
    private val newCode: () -> String,
) {
    fun of(
        connection: Connection,
        player: UUID,
    ): Party? = idOf(connection, player)?.let { load(connection, it) }

    /** Whoever shares a party with one of [players], for those who have a party. */
    fun mates(
        connection: Connection,
        players: Collection<UUID>,
    ): Map<UUID, List<Person>> =
        connection
            .query(
                """
                SELECT mine.player AS viewer, ${person("players")}
                FROM party_members mine
                JOIN party_members theirs ON theirs.party = mine.party AND theirs.player <> mine.player
                JOIN players ON players.id = theirs.player
                WHERE mine.player = ANY (?)
                """,
                clock.instant(),
                players,
            ) { uuid("viewer") to person() }
            .groupBy({ it.first }, { it.second })

    /** Invites a friend, into a new party if there is none yet. */
    fun invite(
        connection: Connection,
        owner: UUID,
        guest: UUID,
    ): Party {
        if (owner == guest) refuse(Reason.YOURSELF)
        if (!friends.areFriends(connection, owner, guest)) refuse(Reason.NOT_FRIENDS)
        val party = ownedOrNew(connection, owner)
        if (party.members.any { it.id == guest }) refuse(Reason.THEY_ARE_IN_YOUR_PARTY)
        if (party.members.size >= MAX_MEMBERS) refuse(Reason.PARTY_FULL)
        val now = clock.instant()
        val invited =
            connection.update(
                """
                INSERT INTO party_invitations (party, player, sent_at) VALUES (?, ?, ?)
                ON CONFLICT (party, player) DO UPDATE SET sent_at = excluded.sent_at WHERE party_invitations.sent_at < ?
                """,
                party.id,
                guest,
                now,
                now - INVITATIONS_LAST,
            )
        if (invited == 0) refuse(Reason.ALREADY_INVITED)
        return party
    }

    /** Joins the party of [inviter], who sent an invitation not long ago. */
    fun accept(
        connection: Connection,
        player: UUID,
        inviter: UUID,
    ): Party {
        val party = invitation(connection, player, inviter) ?: refuse(Reason.NO_INVITATION)
        return join(connection, player, party)
    }

    fun deny(
        connection: Connection,
        player: UUID,
        inviter: UUID,
    ) {
        val party = invitation(connection, player, inviter) ?: refuse(Reason.NO_INVITATION)
        connection.update("DELETE FROM party_invitations WHERE party = ? AND player = ?", party, player)
    }

    /** Joins a public party. */
    fun joinByCode(
        connection: Connection,
        player: UUID,
        code: String,
    ): Party {
        val party =
            connection.query("SELECT id FROM parties WHERE code = ?", code.uppercase()) { uuid("id") }.firstOrNull()
                ?: refuse(Reason.WRONG_CODE)
        val kicked = "SELECT 1 FROM party_kicks WHERE party = ? AND player = ?"
        if (connection.query(kicked, party, player) {}.isNotEmpty()) refuse(Reason.KICKED_FROM_PARTY)
        return join(connection, player, party)
    }

    fun leave(
        connection: Connection,
        player: UUID,
    ): Parting = part(connection, lockOf(connection, player), player)

    fun kick(
        connection: Connection,
        owner: UUID,
        member: UUID,
    ): Parting {
        if (owner == member) refuse(Reason.YOURSELF)
        val party = owned(connection, owner)
        checkIn(party, member)
        connection.update(
            "INSERT INTO party_kicks (party, player) VALUES (?, ?) ON CONFLICT DO NOTHING",
            party.id,
            member,
        )
        return part(connection, party, member)
    }

    fun promote(
        connection: Connection,
        owner: UUID,
        member: UUID,
    ): Party {
        if (owner == member) refuse(Reason.YOURSELF)
        val party = owned(connection, owner)
        checkIn(party, member)
        connection.update("UPDATE parties SET owner = ? WHERE id = ?", member, party.id)
        return load(connection, party.id)
    }

    /** Ends the party for everybody and answers how it was. */
    fun disband(
        connection: Connection,
        owner: UUID,
    ): Party = owned(connection, owner).also { end(connection, it.id) }

    /** Makes the party public, a new one if there is none yet. Its code stays while it is. */
    fun open(
        connection: Connection,
        owner: UUID,
    ): Party {
        val party = ownedOrNew(connection, owner)
        if (party.code.isPresent) return party
        val free =
            generateSequence(newCode)
                .take(CODE_TRIES)
                .first { connection.query("SELECT 1 FROM parties WHERE code = ?", it) {}.isEmpty() }
        connection.update("UPDATE parties SET code = ? WHERE id = ?", free, party.id)
        return load(connection, party.id)
    }

    fun close(
        connection: Connection,
        owner: UUID,
    ): Party {
        val party = owned(connection, owner)
        connection.update("UPDATE parties SET code = NULL WHERE id = ?", party.id)
        return party
    }

    /** Parts with everybody who lost the connection and did not come back in time. */
    fun dropLost(connection: Connection): List<Parting> =
        lost(connection).map { it.first }.distinct().flatMap { party ->
            lock(connection, party)
            // Asked again under the lock: another proxy may have been faster, or the player came back.
            lost(connection).filter { it.first == party }.map { (_, player) ->
                part(connection, load(connection, party), player)
            }
        }

    fun cleanUp(connection: Connection) {
        connection.update("DELETE FROM party_invitations WHERE sent_at < ?", clock.instant() - INVITATIONS_LAST)
    }

    private fun lost(connection: Connection): List<Pair<UUID, UUID>> =
        connection.query(
            """
            SELECT party, player FROM party_members JOIN players ON players.id = player
            WHERE seen_at < ? AND NOT present(players, ?) ORDER BY party, place
            """,
            clock.instant() - PLACE_KEPT,
            clock.instant(),
        ) { uuid("party") to uuid("player") }

    private fun join(
        connection: Connection,
        player: UUID,
        party: UUID,
    ): Party {
        // Whoever waits alone in a party of their own loses nothing by leaving it.
        of(connection, player)?.let {
            if (it.id == party || it.members.size > 1) refuse(Reason.ALREADY_IN_PARTY)
            end(connection, it.id)
        }
        if (!lock(connection, party)) refuse(Reason.NO_PARTY)
        if (load(connection, party).members.size >= MAX_MEMBERS) refuse(Reason.PARTY_FULL)
        connection.update("DELETE FROM party_invitations WHERE party = ? AND player = ?", party, player)
        enter(connection, player, party)
        return load(connection, party)
    }

    private fun part(
        connection: Connection,
        party: Party,
        player: UUID,
    ): Parting {
        val (gone, remaining) = party.members.partition { it.id == player }
        connection.update("DELETE FROM party_members WHERE player = ?", player)
        val heir = successor(remaining)
        if (heir == null) {
            end(connection, party.id)
            return Parting(party, gone.single(), null)
        }
        if (party.owner == player) connection.update("UPDATE parties SET owner = ? WHERE id = ?", heir.id, party.id)
        return Parting(party, gone.single(), load(connection, party.id))
    }

    private fun invitation(
        connection: Connection,
        player: UUID,
        inviter: UUID,
    ): UUID? =
        connection
            .query(
                """
                SELECT party_invitations.party
                FROM party_invitations JOIN party_members ON party_members.party = party_invitations.party
                WHERE party_invitations.player = ? AND party_members.player = ? AND sent_at >= ?
                """,
                player,
                inviter,
                clock.instant() - INVITATIONS_LAST,
            ) { uuid("party") }
            .firstOrNull()

    private fun ownedOrNew(
        connection: Connection,
        owner: UUID,
    ): Party {
        if (idOf(connection, owner) != null) return owned(connection, owner)
        val id = newId()
        connection.update(
            "INSERT INTO parties (id, owner, created_at) VALUES (?, ?, ?)",
            id,
            owner,
            clock.instant(),
        )
        enter(connection, owner, id)
        return load(connection, id)
    }

    private fun enter(
        connection: Connection,
        player: UUID,
        party: UUID,
    ) {
        connection.update("INSERT INTO party_members (player, party) VALUES (?, ?)", player, party)
    }

    private fun owned(
        connection: Connection,
        owner: UUID,
    ): Party = lockOf(connection, owner).also { if (it.owner != owner) refuse(Reason.NOT_PARTY_OWNER) }

    private fun lockOf(
        connection: Connection,
        player: UUID,
    ): Party {
        val id = idOf(connection, player) ?: refuse(Reason.NO_PARTY)
        lock(connection, id)
        // They may have left while this waited for the lock.
        if (idOf(connection, player) != id) refuse(Reason.NO_PARTY)
        return load(connection, id)
    }

    private fun lock(
        connection: Connection,
        party: UUID,
    ): Boolean = connection.query("SELECT 1 FROM parties WHERE id = ? FOR UPDATE", party) {}.isNotEmpty()

    private fun checkIn(
        party: Party,
        member: UUID,
    ) {
        if (party.members.none { it.id == member }) refuse(Reason.NOT_IN_YOUR_PARTY)
    }

    private fun end(
        connection: Connection,
        party: UUID,
    ) {
        connection.update("DELETE FROM parties WHERE id = ?", party)
    }

    private fun idOf(
        connection: Connection,
        player: UUID,
    ): UUID? =
        connection.query("SELECT party FROM party_members WHERE player = ?", player) { uuid("party") }.firstOrNull()

    private fun load(
        connection: Connection,
        party: UUID,
    ): Party {
        val members =
            connection.query(
                """
                SELECT ${person("players")} FROM party_members JOIN players ON players.id = player
                WHERE party = ? ORDER BY place
                """,
                clock.instant(),
                party,
            ) { person() }
        return connection
            .query("SELECT owner, code FROM parties WHERE id = ?", party) {
                PartyOfPlayers(party, uuid("owner"), members, Optional.ofNullable(getString("code")))
            }.single()
    }

    companion object {
        /** How long somebody who lost the connection keeps their place. */
        val PLACE_KEPT: Duration = Duration.ofMinutes(5)
        val INVITATIONS_LAST: Duration = Duration.ofMinutes(5)
        private const val CODE_TRIES = 20
    }
}

/** Codes that nobody mistypes: without letters and digits that look alike. */
fun codes(random: RandomGenerator): () -> String =
    { String(CharArray(CODE_LENGTH) { CODE_LETTERS[random.nextInt(CODE_LETTERS.length)] }) }

private const val CODE_LENGTH = 5
private const val CODE_LETTERS = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
