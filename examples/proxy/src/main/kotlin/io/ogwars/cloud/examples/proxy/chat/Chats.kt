package io.ogwars.cloud.examples.proxy.chat

import io.ogwars.cloud.examples.api.Person
import io.ogwars.cloud.examples.core.Reason
import io.ogwars.cloud.examples.core.Refusal
import io.ogwars.cloud.examples.proxy.Hub
import io.ogwars.cloud.examples.proxy.TextCommand
import io.ogwars.cloud.examples.proxy.done
import com.velocitypowered.api.proxy.Player
import java.util.concurrent.CompletableFuture

/** `/msg` and `/r` between friends and `/p` in the party, on the whole network. OgCloud has the say in all of them. */
internal class Chats(
    private val hub: Hub,
) {
    val message =
        TextCommand(hub) { player, text ->
            val (name, words) = text.split(SPACES, limit = 2).let { it.first() to it.getOrElse(1) { "" } }
            if (words.isEmpty()) return@TextCommand usage(player, "chat.usage.msg")
            hub.database.run { hub.players.named(it, name) }.thenCompose { write(player, it, words) }
        }

    val reply =
        TextCommand(hub) { player, text ->
            if (text.isEmpty()) return@TextCommand usage(player, "chat.usage.r")
            val partner =
                hub.voice.partnerOf(player.uniqueId) ?: return@TextCommand usage(player, "chat.nobody-to-answer")
            hub.database.run { hub.players.known(it, partner) }.thenCompose { write(player, it, text) }
        }

    val party =
        TextCommand(hub) { player, text ->
            if (text.isEmpty()) return@TextCommand usage(player, "chat.usage.p")
            hub.database
                .run { hub.parties.of(it, player.uniqueId) ?: throw Refusal(Reason.NO_PARTY) }
                .thenCompose { party ->
                    ifAllowed(player, text, "party ${party.id}") {
                        hub.names.of(player.uniqueId, player.username).thenAccept { name ->
                            val line = hub.texts.of("chat.party", "player" to name, "text" to text)
                            hub.voice.tell(party.members.map(Person::id), line)
                        }
                    }
                }
        }

    private fun write(
        player: Player,
        friend: Person,
        text: String,
    ): CompletableFuture<*> {
        if (friend.id == player.uniqueId) throw Refusal(Reason.YOURSELF)
        if (!friend.online) throw Refusal(Reason.OFFLINE)
        return hub.database.run { hub.friends.areFriends(it, player.uniqueId, friend.id) }.thenCompose { friends ->
            if (!friends) throw Refusal(Reason.NOT_FRIENDS)
            ifAllowed(player, text, friend.name) {
                hub.names.of(player.uniqueId, player.username).thenCombine(hub.names.of(friend)) { mine, theirs ->
                    hub.voice.nowWith(player.uniqueId, friend.id)
                    player.sendMessage(hub.texts.of("chat.sent", "player" to theirs, "text" to text))
                    val received = hub.texts.of("chat.received", "player" to mine, "text" to text)
                    hub.voice.tell(listOf(friend.id), received, from = player.uniqueId)
                }
            }
        }
    }

    /** Muted players and whatever the network's chat rules hold back stay silent; OgCloud has told the player why. */
    private fun ifAllowed(
        player: Player,
        text: String,
        to: String,
        send: () -> CompletableFuture<*>,
    ): CompletableFuture<*> =
        hub.ogcloud.moderation
            .mayWrite(player.uniqueId, text, to)
            .thenCompose { may -> if (may) send() else done() }

    private fun usage(
        player: Player,
        key: String,
    ): CompletableFuture<*> {
        player.sendMessage(hub.texts.line(key))
        return done()
    }

    private companion object {
        val SPACES = Regex("\\s+")
    }
}
