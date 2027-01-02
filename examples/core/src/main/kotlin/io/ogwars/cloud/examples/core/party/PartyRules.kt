package io.ogwars.cloud.examples.core.party

import io.ogwars.cloud.examples.api.Party
import io.ogwars.cloud.examples.api.Person
import io.ogwars.cloud.sdk.GameState
import java.util.Optional
import java.util.UUID

/** The one size for everybody, whatever their rank. */
const val MAX_MEMBERS = 64

data class PartyOfPlayers(
    override val id: UUID,
    override val owner: UUID,
    override val members: List<Person>,
    override val code: Optional<String>,
) : Party

/** Who takes over when the owner is gone: of those who are there, whoever has been in the party the longest. */
fun successor(remaining: List<Person>): Person? = remaining.firstOrNull { it.online } ?: remaining.firstOrNull()

/** A running server as far as a party cares. */
data class Place(
    val serverId: String,
    val name: String,
    val group: String,
    val players: Int,
    val slots: Int,
    val state: GameState,
) {
    val room get() = slots - players

    /** Its round has not begun. */
    val waiting get() = state == GameState.LOBBY
}

/** What comes of it when a party's owner goes to another server. */
sealed interface Move {
    /** The owner goes to [place], and [followers] after them. [staying] are kept by their running round. */
    data class Go(
        val place: Place,
        val followers: List<Person>,
        val staying: List<Person>,
    ) : Move

    /** The owner goes alone to a running round, which has no room for [followers]. */
    data class NoRoomToWatch(
        val place: Place,
        val followers: List<Person>,
    ) : Move

    /** No server of the group has room for [players], so a new one has to start. */
    data class NeedsServer(
        val group: String,
        val players: Int,
    ) : Move

    /** More [players] than any server of the group has [slots]. */
    data class TooMany(
        val slots: Int,
        val players: Int,
    ) : Move
}

/** Plans the way of a [party] whose owner is about to enter [target], with every [places] of the network. */
fun planMove(
    party: Party,
    target: Place,
    places: List<Place>,
): Move {
    val whereabouts = places.associateBy(Place::serverId)
    val others =
        party.members.filter { it.id != party.owner && it.online && it.serverId.orElse(null) != target.serverId }
    val (staying, followers) =
        others.partition { member -> member.serverId.map { whereabouts[it]?.state == GameState.INGAME }.orElse(false) }
    val players = followers.size + 1
    if (target.room >= players || followers.isEmpty()) return Move.Go(target, followers, staying)
    if (!target.waiting) return Move.NoRoomToWatch(target, followers)
    val group = places.filter { it.group == target.group } + target
    val better = group.filter { it.waiting && it.room >= players }.maxByOrNull(Place::players)
    if (better != null) return Move.Go(better, followers, staying)
    val slots = group.maxOf(Place::slots)
    return if (players > slots) Move.TooMany(slots, players) else Move.NeedsServer(target.group, players)
}
