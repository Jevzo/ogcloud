package io.ogwars.cloud.examples.paper

import io.ogwars.cloud.examples.api.Coins
import io.ogwars.cloud.examples.api.Friends
import io.ogwars.cloud.examples.api.Mode
import io.ogwars.cloud.examples.api.Network
import io.ogwars.cloud.examples.api.Parties
import io.ogwars.cloud.examples.api.Period
import io.ogwars.cloud.examples.api.Profiles
import io.ogwars.cloud.examples.api.Round
import io.ogwars.cloud.examples.api.Stats
import io.ogwars.cloud.examples.core.Signals
import io.ogwars.cloud.examples.core.data.Database
import io.ogwars.cloud.examples.core.friend.FriendBook
import io.ogwars.cloud.examples.core.party.PartyBook
import io.ogwars.cloud.examples.core.party.codes
import io.ogwars.cloud.examples.core.player.Players
import io.ogwars.cloud.examples.core.stats.Purse
import io.ogwars.cloud.examples.core.stats.ScoreBook
import java.time.Clock
import java.util.Optional
import java.util.UUID
import java.util.random.RandomGenerator
import javax.sql.DataSource

/** The network as a game server sees it: it reads everything, but leaves friends and parties to the proxies. */
internal class PaperNetwork(
    private val books: Database,
    private val signals: Signals,
    clock: Clock,
) : Network {
    private val players = Players(clock)
    private val friendBook = FriendBook(clock)
    private val partyBook = PartyBook(clock, friendBook, UUID::randomUUID, codes(RandomGenerator.getDefault()))
    private val purse = Purse()
    private val scores = ScoreBook(clock, purse)

    override val database: DataSource get() = books.source

    override val coins =
        object : Coins {
            override fun balance(player: UUID) = books.run { purse.balance(it, player) }

            override fun give(
                player: UUID,
                amount: Long,
            ) = books.run { purse.give(it, player, amount) }

            override fun take(
                player: UUID,
                amount: Long,
            ) = books.run { purse.take(it, player, amount) }
        }

    override val stats =
        object : Stats {
            override fun register(mode: Mode) = books.run { scores.register(it, mode) }.thenAccept {}

            override fun finish(round: Round) = books.run { scores.finish(it, round) }.thenAccept {}

            override fun of(
                player: UUID,
                mode: String,
                period: Period,
            ) = books.run { scores.of(it, player, mode, period) }

            override fun top(
                mode: String,
                period: Period,
                limit: Int,
            ) = books.run { scores.top(it, mode, period, limit) }

            override fun modes() = books.run(scores::modes)
        }

    override val friends =
        object : Friends {
            override fun of(player: UUID) = books.run { friendBook.of(it, player) }

            override fun requests(player: UUID) = books.run { friendBook.requests(it, player) }
        }

    override val parties = Parties { player -> books.run { Optional.ofNullable(partyBook.of(it, player)) } }

    override val profiles = Profiles { all -> books.run { players.profiles(it, all) } }

    override fun run(
        player: UUID,
        command: String,
    ) = signals.ask(player, command)
}
