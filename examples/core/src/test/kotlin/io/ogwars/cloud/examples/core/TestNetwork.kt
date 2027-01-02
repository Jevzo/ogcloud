package io.ogwars.cloud.examples.core

import io.ogwars.cloud.examples.core.friend.FriendBook
import io.ogwars.cloud.examples.core.party.PartyBook
import io.ogwars.cloud.examples.core.player.Players
import io.ogwars.cloud.examples.core.stats.Purse
import io.ogwars.cloud.examples.core.stats.ScoreBook
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.sql.Connection
import java.util.UUID
import java.util.concurrent.CompletionException
import java.util.random.RandomGenerator

/** The books of a network whose players are on one proxy, unless a test says otherwise. */
class TestNetwork {
    val clock = TestClock()
    val database = TestDatabase.migrated()
    val players = Players(clock)
    val friends = FriendBook(clock)
    val parties =
        PartyBook(
            clock,
            friends,
            UUID::randomUUID,
            io.ogwars.cloud.examples.core.party
                .codes(RandomGenerator.of("Random")),
        )
    val purse = Purse()
    val scores = ScoreBook(clock, purse)

    fun <T> run(work: (Connection) -> T): T =
        try {
            database.run(work).join()
        } catch (e: CompletionException) {
            throw e.cause ?: e
        }

    fun joined(
        name: String,
        proxy: String = PROXY,
    ): UUID = UUID.randomUUID().also { id -> run { players.arrived(it, id, name, proxy, false) } }

    fun befriend(
        player: UUID,
        vararg others: UUID,
    ) = others.forEach { other ->
        run { friends.ask(it, other, player) }
        run { friends.accept(it, player, other) }
    }

    fun refused(
        reason: Reason,
        work: (Connection) -> Any?,
    ) {
        shouldThrow<Refusal> { run(work) }.reason shouldBe reason
    }

    companion object {
        const val PROXY = "p-1"
    }
}
