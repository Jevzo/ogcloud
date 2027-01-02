package io.ogwars.cloud.examples.proxy

import io.ogwars.cloud.examples.core.SignalListener
import io.ogwars.cloud.examples.core.Tell
import io.ogwars.cloud.examples.proxy.chat.Chats
import io.ogwars.cloud.examples.proxy.friend.FriendCommand
import io.ogwars.cloud.examples.proxy.party.PartyCommand
import io.ogwars.cloud.examples.proxy.party.PartyMoves
import io.ogwars.cloud.examples.proxy.party.PartyNews
import io.ogwars.cloud.examples.proxy.party.PartyTablist
import io.ogwars.cloud.examples.proxy.stats.CoinsCommand
import io.ogwars.cloud.examples.proxy.stats.StatsCommand
import io.ogwars.cloud.examples.proxy.stats.TopCommand
import com.velocitypowered.api.command.Command
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.server.RegisteredServer
import java.time.Duration
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CompletableFuture

/** Every part of the plugin, and what each has to do when a player comes, moves or goes. */
internal class NetworkModules(
    private val hub: Hub,
) : SignalListener,
    AutoCloseable {
    private val presence = Presence(hub)
    private val news = PartyNews(hub)
    private val moves = PartyMoves(hub, news)
    private val tablist = PartyTablist(hub)
    private val friends = FriendCommand(hub)
    private val parties = PartyCommand(hub, news)
    private val chats = Chats(hub)
    private val signals = hub.signals.listen(this)

    val commands: Map<List<String>, Command> =
        mapOf(
            listOf("friend", "f") to friends.command,
            listOf("party") to parties.command,
            listOf("msg", "tell", "w") to chats.message,
            listOf("r", "reply") to chats.reply,
            listOf("p", "pc") to chats.party,
            listOf("coins") to CoinsCommand(hub),
            listOf("stats") to StatsCommand(hub),
            listOf("top") to TopCommand(hub),
        )

    val tasks: List<Pair<Duration, Runnable>> =
        listOf(
            Duration.ofMinutes(1) to Runnable(presence::stillHere),
            Duration.ofSeconds(5) to Runnable(presence::checkHidden),
            Duration.ofSeconds(2) to Runnable(moves::checkAwaited),
            Duration.ofSeconds(1) to Runnable(tablist::refresh),
            // A message that a party changed may get lost.
            Duration.ofSeconds(30) to Runnable { tablist.reload(hub.proxy.allPlayers.map(Player::getUniqueId)) },
            Duration.ofSeconds(30) to Runnable(::dropLost),
            Duration.ofHours(1) to Runnable(::cleanUp),
        )

    fun arrived(player: Player): CompletableFuture<*> =
        presence.arrived(player).thenRun { tablist.reload(listOf(player.uniqueId)) }

    /** Where a player goes who is about to leave [from] for [to], or null when they stay. */
    fun goes(
        player: Player,
        from: String,
        to: String,
    ): CompletableFuture<String?> = moves.goes(player, from, to)

    fun server(id: String?): Optional<RegisteredServer> = Optional.ofNullable(id).flatMap(hub.proxy::getServer)

    fun moved(
        player: Player,
        serverId: String,
    ) {
        presence.moved(player, serverId)
        moves.arrived(player, serverId)
    }

    fun left(player: Player) {
        // A login that gave up, or the older of two connections of one player, who is still here.
        if (hub.proxy.getPlayer(player.uniqueId).isPresent) return
        presence.left(player)
        moves.left(player)
        tablist.left(player.uniqueId)
    }

    override fun told(tell: Tell) = hub.voice.heard(tell)

    override fun partyChanged(players: Collection<UUID>) = tablist.reload(players)

    override fun asked(
        player: UUID,
        command: String,
    ) {
        val there = hub.proxy.getPlayer(player).orElse(null) ?: return
        val words = command.split(' ').filter(String::isNotBlank)
        when (words.firstOrNull()) {
            "friend" -> friends.command.run(there, words.drop(1))
            "party" -> parties.command.run(there, words.drop(1))
        }
    }

    private fun dropLost() {
        hub.database.run(hub.parties::dropLost).whenComplete { partings, error ->
            if (error != null) {
                log.log(
                    System.Logger.Level.WARNING,
                    "Could not look for players who lost their place in a party",
                    error,
                )
            } else {
                partings.forEach { news.parted(it, "party.lost-for-good") }
            }
        }
    }

    private fun cleanUp() {
        parties.cleanUp()
        hub.names.cleanUp()
        hub.database
            .run {
                hub.friends.cleanUp(it)
                hub.parties.cleanUp(it)
                hub.scores.cleanUp(it)
            }.whenComplete { _, error ->
                if (error != null) log.log(System.Logger.Level.WARNING, "Could not clean up the database", error)
            }
    }

    override fun close() = signals.close()

    private companion object {
        val log: System.Logger = System.getLogger(NetworkModules::class.java.name)
    }
}
