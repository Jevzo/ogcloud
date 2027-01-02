package io.ogwars.cloud.examples.proxy

import io.ogwars.cloud.examples.api.Person
import io.ogwars.cloud.examples.core.Reason
import io.ogwars.cloud.examples.core.Refusal
import io.ogwars.cloud.examples.core.Signals
import io.ogwars.cloud.examples.core.data.Database
import io.ogwars.cloud.examples.core.friend.FriendBook
import io.ogwars.cloud.examples.core.party.PartyBook
import io.ogwars.cloud.examples.core.party.Places
import io.ogwars.cloud.examples.core.party.codes
import io.ogwars.cloud.examples.core.player.Names
import io.ogwars.cloud.examples.core.player.Players
import io.ogwars.cloud.examples.core.stats.Purse
import io.ogwars.cloud.examples.core.stats.ScoreBook
import io.ogwars.cloud.examples.core.text.Texts
import io.ogwars.cloud.sdk.OgCloudException
import io.ogwars.cloud.sdk.OgCloudProxy
import com.velocitypowered.api.command.CommandSource
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ProxyServer
import java.sql.Connection
import java.time.Clock
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.random.RandomGenerator

/** What every part of the plugin works with. */
internal class Hub(
    val proxy: ProxyServer,
    val ogcloud: OgCloudProxy,
    val database: Database,
    val texts: Texts,
    val clock: Clock,
    random: RandomGenerator,
    /** The group whose servers a party's owner visits alone. */
    val lobby: String,
) {
    val players = Players(clock)
    val friends = FriendBook(clock)
    val parties = PartyBook(clock, friends, UUID::randomUUID, codes(random))
    val purse = Purse()
    val scores = ScoreBook(clock, purse)
    val signals = Signals(ogcloud.liveChannels)
    val voice = Voice(proxy, signals, texts)
    val names = Names(ogcloud, clock)
    val places = Places(ogcloud, clock)

    /** Asks the database something about the player called [name], who has to be known. */
    fun <T> about(
        name: String,
        work: (Connection, Person) -> T,
    ): CompletableFuture<T> = database.run { work(it, players.named(it, name)) }

    fun friends(player: Player): CompletableFuture<List<Person>> = database.run { friends.of(it, player.uniqueId) }

    /** Lets [source] read why what they asked for did not go. */
    fun <T> answer(
        source: CommandSource,
        answer: CompletableFuture<T>,
    ) {
        answer.whenComplete { _, error ->
            if (error != null) source.sendMessage(words(error))
        }
    }

    private fun words(error: Throwable) =
        when (val cause = if (error is CompletionException) error.cause ?: error else error) {
            is Refusal -> {
                texts.line("refused.${cause.reason.key}")
            }

            is OgCloudException -> {
                texts.line("refused.by-ogcloud", "reason" to cause.message.orEmpty())
            }

            else -> {
                log.log(System.Logger.Level.WARNING, "A command failed", cause)
                texts.line("refused.broken")
            }
        }

    companion object {
        private val log = System.getLogger(Hub::class.java.name)
    }
}

/** As in `messages.properties`: `refused.party-full`. */
internal val Reason.key get() = name.lowercase().replace('_', '-')

internal val Player.serverId: String? get() = currentServer.map { it.serverInfo.name }.orElse(null)
