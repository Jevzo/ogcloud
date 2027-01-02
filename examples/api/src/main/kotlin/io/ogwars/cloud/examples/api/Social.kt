package io.ogwars.cloud.examples.api

import java.time.Duration
import java.time.Instant
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CompletableFuture

/** Somebody on the network, as their friends and their party see them. */
interface Person {
    val id: UUID
    val name: String

    /** False too for a moderator who hides. */
    val online: Boolean

    /** The server they are on. */
    val serverId: Optional<String>
}

/** Who is friends with whom. Players change it with `/friend` or through [Network.run]. */
interface Friends {
    /** A player's friends, those who are online first, then by name. */
    fun of(player: UUID): CompletableFuture<List<Person>>

    /** Who wants to be friends with a player, the newest first. */
    fun requests(player: UUID): CompletableFuture<List<Person>>
}

/** Players who play together. They change it with `/party` or through [Network.run]. */
fun interface Parties {
    fun of(player: UUID): CompletableFuture<Optional<Party>>
}

interface Party {
    val id: UUID
    val owner: UUID

    /** With the owner, in the order they joined in. */
    val members: List<Person>

    /** What others join a public party by; empty while it is private. */
    val code: Optional<String>
}

fun interface Profiles {
    /** For many at once, such as everybody on the server; somebody who never was on the network is missing. */
    fun of(players: Collection<UUID>): CompletableFuture<Map<UUID, Profile>>
}

interface Profile {
    val name: String
    val coins: Long

    /** On the whole network; the last minute may be missing. */
    val playtime: Duration
    val firstSeen: Instant
    val friends: Int
    val friendsOnline: Int
}
