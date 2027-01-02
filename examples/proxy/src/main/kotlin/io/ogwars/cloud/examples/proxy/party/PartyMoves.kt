package io.ogwars.cloud.examples.proxy.party

import io.ogwars.cloud.examples.api.Party
import io.ogwars.cloud.examples.api.Person
import io.ogwars.cloud.examples.core.party.Move
import io.ogwars.cloud.examples.core.party.Place
import io.ogwars.cloud.examples.core.party.planMove
import io.ogwars.cloud.examples.proxy.Hub
import io.ogwars.cloud.examples.proxy.done
import io.ogwars.cloud.examples.proxy.serverId
import io.ogwars.cloud.sdk.ServerState
import com.velocitypowered.api.proxy.Player
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

/** Takes a party along when its owner goes to another server, and sees to it that there is room for all of them. */
internal class PartyMoves(
    private val hub: Hub,
    private val news: PartyNews,
) {
    /** What is left to do once an owner has reached their server. */
    private val onArrival = ConcurrentHashMap<UUID, Move.Go>()

    /** The servers that start for an owner's party. */
    private val awaited = ConcurrentHashMap<UUID, Awaited>()

    /**
     * Asked before [player] leaves [from] for [to]: answers the server they go to, which is another one when the party
     * does not fit, or null when they stay. Whoever owns no party just goes.
     */
    fun goes(
        player: Player,
        from: String,
        to: String,
    ): CompletableFuture<String?> {
        onArrival -= player.uniqueId
        return hub.database.run { hub.parties.of(it, player.uniqueId) }.thenCompose { party ->
            // Nobody follows a moderator who hides, which would show where they are.
            val leads =
                party != null && party.owner == player.uniqueId &&
                    party.members.any { it.id == party.owner && it.online }
            if (!leads || party.members.size == 1) return@thenCompose CompletableFuture.completedFuture(to)
            hub.places.all().thenCompose { places -> takeAlong(player, party, from, to, places) }
        }
    }

    private fun takeAlong(
        player: Player,
        party: Party,
        from: String,
        to: String,
        places: List<Place>,
    ): CompletableFuture<String?> {
        val target = places.find { it.serverId == to }
        if (target == null || target.group == hub.lobby) return CompletableFuture.completedFuture(to)
        return when (val move = planMove(party, target, places)) {
            is Move.Go -> {
                awaited -= player.uniqueId
                onArrival[player.uniqueId] = move
                if (move.place != target) {
                    hub.voice.say(party.ids, "party.elsewhere", "full" to target.name, "server" to move.place.name)
                }
                CompletableFuture.completedFuture(move.place.serverId)
            }

            is Move.NoRoomToWatch -> {
                owner(party) { news.tell(move.followers.ids, "party.no-room-to-watch", it, "server" to target.name) }
                CompletableFuture.completedFuture(to)
            }

            is Move.TooMany -> {
                hub.voice.say(player.uniqueId, "party.too-many", "players" to move.players, "slots" to move.slots)
                CompletableFuture.completedFuture(null)
            }

            is Move.NeedsServer -> {
                start(player, party, move, inLobby = places.find { it.serverId == from }?.group == hub.lobby)
            }
        }
    }

    /** Has a server started for the party, and brings the owner to the lobby until it runs. */
    private fun start(
        player: Player,
        party: Party,
        move: Move.NeedsServer,
        inLobby: Boolean,
    ): CompletableFuture<String?> {
        if (awaited[player.uniqueId]?.group == move.group) {
            hub.voice.say(player.uniqueId, "party.still-starting", "group" to move.group)
            return CompletableFuture.completedFuture(null)
        }
        return hub.ogcloud.requestServer(move.group).handle { server, error ->
            if (error != null) {
                log.log(System.Logger.Level.INFO, "No server of ${move.group} for a party: ${error.message}")
                hub.voice.say(player.uniqueId, "party.no-server", "group" to move.group, "players" to move.players)
                return@handle null
            }
            awaited[player.uniqueId] = Awaited(server, move.group, hub.clock.instant() + PATIENCE)
            hub.voice.say(party.ids, "party.requested", "group" to move.group, "players" to move.players)
            if (!inLobby) hub.ogcloud.transferPlayerToGroup(player.uniqueId, hub.lobby, null)
            null
        }
    }

    /** Once an owner is on their server, the others follow; whoever plays a round gets to choose. */
    fun arrived(
        player: Player,
        serverId: String,
    ) {
        val move = onArrival.remove(player.uniqueId) ?: return
        if (move.place.serverId != serverId) return
        move.followers.forEach { hub.ogcloud.transferPlayer(it.id, serverId) }
        hub.names.of(player.uniqueId, player.username).thenAccept { name ->
            val server = "server" to move.place.name
            hub.voice.say(move.followers.ids, "party.taken-along", "player" to name, server)
            val follow = hub.texts.button("party.button.follow", "/party follow")
            hub.voice.say(move.staying.ids, "party.still-playing", "player" to name, server, "follow" to follow)
        }
    }

    fun left(player: Player) {
        onArrival -= player.uniqueId
        awaited -= player.uniqueId
    }

    /** Every other second: moves the owners whose server runs by now, or stops waiting for it. */
    fun checkAwaited() {
        val now = hub.clock.instant()
        awaited.forEach { (owner, server) ->
            val player = hub.proxy.getPlayer(owner).orElse(null)
            if (player == null || server.until <= now) {
                awaited.remove(owner, server)
                hub.voice.say(owner, "party.not-started", "group" to server.group)
                return@forEach
            }
            hub.ogcloud.server(server.id).thenAccept { found ->
                // Going there takes the others along, as whenever an owner goes somewhere.
                val runs = found.map { it.state == ServerState.RUNNING }.orElse(false)
                if (runs && awaited.remove(owner, server)) hub.ogcloud.transferPlayer(owner, server.id)
            }
        }
    }

    private fun owner(
        party: Party,
        work: (Person) -> Unit,
    ) = work(party.members.first { it.id == party.owner })

    private val List<Person>.ids get() = map(Person::id)

    private data class Awaited(
        val id: String,
        val group: String,
        val until: Instant,
    )

    companion object {
        /** A server that takes longer is not coming. */
        val PATIENCE: Duration = Duration.ofMinutes(5)
        private val log = System.getLogger(PartyMoves::class.java.name)
    }
}
