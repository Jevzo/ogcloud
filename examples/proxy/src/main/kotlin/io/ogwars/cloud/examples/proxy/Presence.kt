package io.ogwars.cloud.examples.proxy

import io.ogwars.cloud.examples.api.Party
import com.velocitypowered.api.proxy.Player
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

/** Writes down who is on this proxy and where, and lets their friends and their party know. */
internal class Presence(
    private val hub: Hub,
) {
    private val proxyId = hub.ogcloud.serverId

    /** Moderators here whom nobody may see, or of whom that is not known yet. */
    private val hidden = ConcurrentHashMap.newKeySet<UUID>()

    /** Before a player reaches their first server, so that its plugins find them in the database. */
    fun arrived(player: Player): CompletableFuture<*> {
        val mayHide = player.hasPermission(HIDE)
        if (mayHide) hidden += player.uniqueId
        return hub.database
            .run { hub.players.arrived(it, player.uniqueId, player.username, proxyId, mayHide) }
            .thenAccept { wasAway -> if (wasAway && !mayHide) tellFriends(player, "friend.online") }
            .thenRun { greet(player) }
    }

    private fun greet(player: Player) {
        hub.database
            .run { hub.friends.requests(it, player.uniqueId).size to hub.parties.of(it, player.uniqueId) }
            .thenAccept { (requests, party) ->
                if (requests > 0) {
                    val show = hub.texts.button("friend.button.show", "/friend requests")
                    player.sendMessage(
                        hub.texts.line("friend.requests.waiting", "requests" to requests, "show" to show),
                    )
                }
                if (party != null && player.uniqueId !in hidden) tellParty(player, party, "party.back")
            }.logged("greet a player")
    }

    fun moved(
        player: Player,
        serverId: String,
    ) {
        hub.database.run { hub.players.moved(it, player.uniqueId, proxyId, serverId) }.logged("note a move")
    }

    fun left(player: Player) {
        val wasHidden = hidden.remove(player.uniqueId)
        hub.voice.forget(player.uniqueId)
        hub.database
            .run { connection ->
                // False when the player is on another proxy by now.
                hub.players
                    .left(connection, player.uniqueId, proxyId)
                    .let { gone -> gone to hub.parties.of(connection, player.uniqueId) }
            }.thenAccept { (gone, party) ->
                if (!gone) return@thenAccept
                if (wasHidden) return@thenAccept
                tellFriends(player, "friend.offline")
                if (party != null) tellParty(player, party, "party.lost")
            }.logged("note that a player left")
    }

    /** Once a minute: whoever is here stays online, also one whose arrival got lost. */
    fun stillHere() {
        val here = hub.proxy.allPlayers.associateBy(Player::getUniqueId)
        hub.database
            .run { connection ->
                val known = hub.players.stillHere(connection, here.mapValues { it.value.serverId }, proxyId)
                (here - known).forEach { (id, player) ->
                    hub.players.arrived(connection, id, player.username, proxyId, id in hidden)
                }
            }.logged("note who is here")
    }

    /** Every few seconds: a moderator who hides is gone for their friends, and back when they show themselves. */
    fun checkHidden() {
        hub.proxy.allPlayers.filter { it.uniqueId in hidden || it.hasPermission(HIDE) }.forEach { player ->
            // OgCloud finds nobody who hides.
            hub.ogcloud
                .findPlayer(player.uniqueId)
                .thenAccept { found -> if (player.isActive) show(player, found.isPresent) }
                .logged("ask whether a moderator hides")
        }
    }

    private fun show(
        player: Player,
        visible: Boolean,
    ) {
        if (visible) hidden -= player.uniqueId else hidden += player.uniqueId
        hub.database
            .run { hub.players.hide(it, player.uniqueId, !visible) }
            .thenAccept { changed ->
                if (changed) tellFriends(player, if (visible) "friend.online" else "friend.offline")
            }.logged("note whether a moderator hides")
    }

    private fun tellFriends(
        player: Player,
        key: String,
    ) {
        hub.database
            .run { hub.friends.listeners(it, player.uniqueId) }
            .thenCombine(hub.names.of(player.uniqueId, player.username)) { friends, name ->
                hub.voice.say(friends, key, "friend" to name)
            }.logged("tell a player's friends")
    }

    private fun tellParty(
        player: Player,
        party: Party,
        key: String,
    ) {
        val others = party.members.map { it.id } - player.uniqueId
        if (others.isEmpty()) return
        hub.names.of(player.uniqueId, player.username).thenAccept { hub.voice.say(others, key, "player" to it) }
        hub.signals.partyChanged(party.members.map { it.id })
    }

    private fun CompletableFuture<*>.logged(what: String) {
        whenComplete { _, error ->
            if (error != null) log.log(System.Logger.Level.WARNING, "Could not $what", error)
        }
    }

    private companion object {
        /** Whoever holds it can hide from players with OgCloud's `/ogcloud vanish`. */
        const val HIDE = "ogcloud.mod.vanish"
        val log: System.Logger = System.getLogger(Presence::class.java.name)
    }
}
