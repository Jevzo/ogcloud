package io.ogwars.cloud.examples.api

import java.util.UUID
import java.util.concurrent.CompletableFuture

/** Stats for each game mode, kept for all time and for each month. */
interface Stats {
    /** Tells the network about a mode, each time your plugin starts. What changed since the last time is taken over. */
    fun register(mode: Mode): CompletableFuture<Void>

    /** Saves a round that is over, all of it or nothing. */
    fun finish(round: Round): CompletableFuture<Void>

    /** A player's stats by their id; what they never did is missing. */
    fun of(
        player: UUID,
        mode: String,
        period: Period,
    ): CompletableFuture<Map<String, Long>>

    /** The best [limit] players by the stat the mode is ranked by. */
    fun top(
        mode: String,
        period: Period,
        limit: Int,
    ): CompletableFuture<List<Standing>>

    fun modes(): CompletableFuture<List<Mode>>
}

enum class Period {
    ALL_TIME,
    THIS_MONTH,
}

/** A game mode by its [id] of `a-z 0-9 _ -`, with the [title] players read. */
class Mode(
    val id: String,
    val title: String,
) {
    private val named = linkedMapOf<String, String>()

    /** What players read for each stat, by the stat's id. */
    val stats: Map<String, String> get() = named

    /** The stat that decides the leaderboard, which is the first one. */
    val rankedBy: String get() = named.keys.first()

    init {
        require(ID.matches(id)) { "A mode's id is made of a-z, 0-9, _ and -: $id" }
        require(title.isNotBlank()) { "The mode $id needs a title" }
    }

    /** Adds a stat; players see them in the order they were added in. */
    fun stat(
        id: String,
        title: String,
    ): Mode {
        require(ID.matches(id)) { "A stat's id is made of a-z, 0-9, _ and -: $id" }
        named[id] = title
        return this
    }

    private companion object {
        val ID = Regex("[a-z0-9_-]{1,32}")
    }
}

/** What a round of a mode brought its players. */
class Round(
    val mode: String,
) {
    private val counted = mutableMapOf<UUID, MutableMap<String, Long>>()
    private val earned = mutableMapOf<UUID, Long>()

    val stats: Map<UUID, Map<String, Long>> get() = counted

    val coins: Map<UUID, Long> get() = earned

    /** Adds to what the player did of [stat] in this round. */
    fun count(
        player: UUID,
        stat: String,
        amount: Long,
    ): Round {
        require(amount >= 0) { "A stat only grows: $stat by $amount" }
        counted.getOrPut(player, ::mutableMapOf).merge(stat, amount, Long::plus)
        return this
    }

    /** Adds to the coins the player gets for this round. */
    fun earn(
        player: UUID,
        amount: Long,
    ): Round {
        require(amount >= 0) { "Nobody loses coins by playing: $amount" }
        earned.merge(player, amount, Long::plus)
        return this
    }
}

/** A place on a leaderboard, 1 being the best; whoever has as much shares it. */
interface Standing {
    val place: Int
    val player: UUID
    val name: String
    val value: Long
}
