package io.ogwars.cloud.examples.proxy.friend

import io.ogwars.cloud.examples.api.Person
import io.ogwars.cloud.examples.core.Reason
import io.ogwars.cloud.examples.core.Refusal
import io.ogwars.cloud.examples.core.player.Switch
import io.ogwars.cloud.examples.proxy.Hub
import io.ogwars.cloud.examples.proxy.Word
import io.ogwars.cloud.examples.proxy.WordCommand
import io.ogwars.cloud.examples.proxy.done
import io.ogwars.cloud.examples.proxy.serverId
import com.velocitypowered.api.proxy.Player
import net.kyori.adventure.text.Component
import java.sql.Connection
import java.util.concurrent.CompletableFuture

/** `/friend`: who is friends with whom, and where they are. */
internal class FriendCommand(
    private val hub: Hub,
) {
    val command =
        WordCommand(
            hub,
            "friend",
            listOf(
                Word("add", PLAYER, offers = ::seen) { player, (name) -> add(player, name) },
                Word("accept", PLAYER, offers = ::asking) { player, (name) -> accept(player, name) },
                Word("deny", PLAYER, offers = ::asking) { player, (name) -> deny(player, name) },
                Word("remove", PLAYER, offers = ::friends) { player, (name) -> remove(player, name) },
                Word("list") { player, rest -> list(player, rest.firstOrNull()?.toIntOrNull() ?: 1) },
                Word("requests") { player, _ -> requests(player) },
                Word("jump", PLAYER, offers = ::friends) { player, (name) -> jump(player, name) },
                Word("toggle", offers = { ready(Switch.entries.map(Switch::word)) }) { player, rest ->
                    toggle(player, rest.firstOrNull())
                },
            ),
        )

    private fun add(
        player: Player,
        name: String,
    ): CompletableFuture<*> =
        about(name) { connection, friend ->
            friend to hub.friends.ask(connection, player.uniqueId, friend.id)
        }.thenAccept { (friend, friends) ->
            if (friends) {
                befriended(player, friend)
            } else {
                hub.names.of(friend).thenAccept { player.sendMessage(hub.texts.line("friend.asked", "friend" to it)) }
                hub.names.of(player.uniqueId, player.username).thenAccept {
                    hub.voice.say(
                        friend.id,
                        "friend.request",
                        "player" to it,
                        "accept" to hub.texts.button("friend.button.accept", "/friend accept ${player.username}"),
                        "deny" to hub.texts.button("friend.button.deny", "/friend deny ${player.username}"),
                    )
                }
            }
        }

    private fun accept(
        player: Player,
        name: String,
    ): CompletableFuture<*> =
        about(name) { connection, friend ->
            hub.friends.accept(connection, player.uniqueId, friend.id)
            friend
        }.thenAccept { befriended(player, it) }

    private fun befriended(
        player: Player,
        friend: Person,
    ) {
        hub.names.of(friend).thenAccept { player.sendMessage(hub.texts.line("friend.added", "friend" to it)) }
        hub.names.of(player.uniqueId, player.username).thenAccept {
            hub.voice.say(friend.id, "friend.added", "friend" to it)
        }
    }

    private fun deny(
        player: Player,
        name: String,
    ): CompletableFuture<*> =
        about(name) { connection, friend ->
            hub.friends.deny(connection, player.uniqueId, friend.id)
            friend
        }.thenCompose(hub.names::of)
            .thenAccept { player.sendMessage(hub.texts.line("friend.denied", "friend" to it)) }

    private fun remove(
        player: Player,
        name: String,
    ): CompletableFuture<*> =
        about(name) { connection, friend ->
            hub.friends.remove(connection, player.uniqueId, friend.id)
            friend
        }.thenCompose(hub.names::of)
            .thenAccept { player.sendMessage(hub.texts.line("friend.removed", "friend" to it)) }

    private fun list(
        player: Player,
        page: Int,
    ): CompletableFuture<*> =
        hub.database.run { hub.friends.of(it, player.uniqueId) }.thenCompose { all ->
            if (all.isEmpty()) {
                player.sendMessage(hub.texts.line("friend.list.empty"))
                return@thenCompose done()
            }
            val pages = (all.size + PAGE - 1) / PAGE
            val shown = page.coerceIn(1, pages)
            val people = all.drop((shown - 1) * PAGE).take(PAGE)
            hub.names.of(people).thenCombine(hub.places.names()) { names, servers ->
                player.sendMessage(
                    hub.texts.line("friend.list", "online" to all.count(Person::online), "friends" to all.size),
                )
                people.forEach { player.sendMessage(row(it, names.getValue(it.id), servers)) }
                if (pages > 1) {
                    val next = hub.texts.button("friend.button.next", "/friend list ${shown % pages + 1}")
                    player.sendMessage(
                        hub.texts.of(
                            "friend.list.page",
                            "page" to shown,
                            "pages" to pages,
                            "next" to next,
                        ),
                    )
                }
            }
        }

    private fun row(
        friend: Person,
        name: Component,
        servers: Map<String, String>,
    ): Component {
        if (!friend.online) return hub.texts.of("friend.list.offline", "friend" to name)
        val server = friend.serverId.map { servers[it] ?: it }.orElse("")
        val jump = hub.texts.button("friend.button.jump", "/friend jump ${friend.name}")
        return hub.texts.of("friend.list.online", "friend" to name, "server" to server, "jump" to jump)
    }

    private fun requests(player: Player): CompletableFuture<*> =
        hub.database.run { hub.friends.requests(it, player.uniqueId) }.thenCompose { all ->
            if (all.isEmpty()) {
                player.sendMessage(hub.texts.line("friend.requests.empty"))
                return@thenCompose done()
            }
            hub.names.of(all.take(PAGE)).thenApply { names ->
                player.sendMessage(hub.texts.line("friend.requests", "requests" to all.size))
                all.take(PAGE).forEach {
                    player.sendMessage(
                        hub.texts.of(
                            "friend.requests.row",
                            "player" to names.getValue(it.id),
                            "accept" to hub.texts.button("friend.button.accept", "/friend accept ${it.name}"),
                            "deny" to hub.texts.button("friend.button.deny", "/friend deny ${it.name}"),
                        ),
                    )
                }
            }
        }

    /** To the friend's server, also into a running round, where the game makes whoever comes late a spectator. */
    private fun jump(
        player: Player,
        name: String,
    ): CompletableFuture<*> =
        about(name) { connection, friend ->
            if (!hub.friends.areFriends(connection, player.uniqueId, friend.id)) throw Refusal(Reason.NOT_FRIENDS)
            if (!hub.players
                    .switches(
                        connection,
                        friend.id,
                    ).getValue(Switch.JUMPS)
            ) {
                throw Refusal(Reason.TAKES_NO_JUMPS)
            }
            friend
        }.thenCompose { friend ->
            // OgCloud knows best where they are, and says nothing of a moderator who hides.
            hub.ogcloud.findPlayer(friend.id).thenCombine(hub.places.all()) { found, places ->
                val server = found.flatMap { it.serverId }.orElseThrow { Refusal(Reason.OFFLINE) }
                if (server == player.serverId) throw Refusal(Reason.SAME_SERVER)
                if (places.any { it.serverId == server && it.room <= 0 }) throw Refusal(Reason.SERVER_FULL)
                friend to server
            }
        }.thenCompose { (friend, server) ->
            hub.names.of(friend).thenAccept { player.sendMessage(hub.texts.line("friend.jump", "friend" to it)) }
            hub.ogcloud.transferPlayer(player.uniqueId, server)
        }

    private fun toggle(
        player: Player,
        word: String?,
    ): CompletableFuture<*> {
        val switch = Switch.entries.find { it.word == word?.lowercase() }
        return hub.database
            .run {
                if (switch != null) hub.players.toggle(it, player.uniqueId, switch)
                hub.players.switches(it, player.uniqueId)
            }.thenAccept { switches ->
                val shown = if (switch == null) switches else switches.filterKeys { it == switch }
                shown.forEach { (each, on) ->
                    val state = if (on) "on" else "off"
                    player.sendMessage(
                        hub.texts.line(
                            "friend.toggle.${each.word}.$state",
                            "switch" to hub.texts.button("friend.button.toggle-$state", "/friend toggle ${each.word}"),
                        ),
                    )
                }
            }
    }

    private fun <T> about(
        name: String,
        work: (Connection, Person) -> T,
    ): CompletableFuture<T> = hub.database.run { work(it, hub.players.named(it, name)) }

    private fun friends(player: Player) =
        hub.database.run { hub.friends.of(it, player.uniqueId) }.thenApply { it.map(Person::name) }

    private fun asking(player: Player) =
        hub.database.run { hub.friends.requests(it, player.uniqueId) }.thenApply { it.map(Person::name) }

    /** Only whom the player sees in their own tablist, which has no moderator who hides. */
    private fun seen(player: Player) = ready(player.tabList.entries.map { it.profile.name } - player.username)

    private fun ready(offers: List<String>) = CompletableFuture.completedFuture(offers)

    private companion object {
        const val PLAYER = "<player>"
        const val PAGE = 10
    }
}

/** As players write it: `/friend toggle jumps`. */
internal val Switch.word get() = name.lowercase()
