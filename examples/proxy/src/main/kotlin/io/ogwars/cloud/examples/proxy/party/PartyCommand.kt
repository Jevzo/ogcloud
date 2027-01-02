package io.ogwars.cloud.examples.proxy.party

import io.ogwars.cloud.examples.api.Party
import io.ogwars.cloud.examples.api.Person
import io.ogwars.cloud.examples.core.Reason
import io.ogwars.cloud.examples.core.Refusal
import io.ogwars.cloud.examples.core.party.PartyBook
import io.ogwars.cloud.examples.proxy.Hub
import io.ogwars.cloud.examples.proxy.Word
import io.ogwars.cloud.examples.proxy.WordCommand
import io.ogwars.cloud.examples.proxy.serverId
import com.velocitypowered.api.proxy.Player
import net.kyori.adventure.text.Component
import java.sql.Connection
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

/** `/party`: who plays together. */
internal class PartyCommand(
    private val hub: Hub,
    private val news: PartyNews,
) {
    /** When each party may announce itself again. */
    private val quietUntil = ConcurrentHashMap<UUID, Instant>()

    val command =
        WordCommand(
            hub,
            "party",
            listOf(
                Word("invite", PLAYER, offers = ::friends) { player, (name) -> invite(player, name) },
                Word("accept", PLAYER) { player, (name) -> accept(player, name) },
                Word("deny", PLAYER) { player, (name) -> deny(player, name) },
                Word("join", "<code>") { player, (code) -> enter(player) { joinByCode(it, player.uniqueId, code) } },
                Word("list") { player, _ -> list(player) },
                Word("leave") { player, _ -> leave(player) },
                Word("follow") { player, _ -> follow(player) },
                Word("kick", PLAYER, offers = ::members) { player, (name) -> kick(player, name) },
                Word("promote", PLAYER, offers = ::members) { player, (name) -> promote(player, name) },
                Word("disband") { player, _ -> disband(player) },
                Word("public", permission = PUBLIC) { player, _ -> open(player) },
                Word("private", permission = PUBLIC) { player, _ -> close(player) },
                Word("announce", permission = PUBLIC) { player, _ -> announce(player) },
            ),
        )

    fun cleanUp() {
        val now = hub.clock.instant()
        quietUntil.values.removeIf { it <= now }
    }

    private fun invite(
        player: Player,
        name: String,
    ): CompletableFuture<*> =
        about(name) { connection, friend ->
            if (!friend.online) throw Refusal(Reason.OFFLINE)
            hub.parties.invite(connection, player.uniqueId, friend.id)
            friend
        }.thenAccept { friend ->
            hub.names.of(friend).thenAccept { player.sendMessage(hub.texts.line("party.invited", "player" to it)) }
            hub.names.of(player.uniqueId, player.username).thenAccept {
                hub.voice.say(
                    friend.id,
                    "party.invitation",
                    "player" to it,
                    "accept" to hub.texts.button("party.button.join", "/party accept ${player.username}"),
                    "deny" to hub.texts.button("party.button.deny", "/party deny ${player.username}"),
                )
            }
        }

    private fun accept(
        player: Player,
        name: String,
    ): CompletableFuture<*> = enter(player) { accept(it, player.uniqueId, hub.players.named(it, name).id) }

    private fun deny(
        player: Player,
        name: String,
    ): CompletableFuture<*> =
        about(name) { connection, owner ->
            hub.parties.deny(connection, player.uniqueId, owner.id)
            owner
        }.thenAccept { owner ->
            player.sendMessage(hub.texts.line("party.denied"))
            hub.names.of(player.uniqueId, player.username).thenAccept {
                hub.voice.say(owner.id, "party.they-denied", "player" to it)
            }
        }

    private fun enter(
        player: Player,
        join: PartyBook.(Connection) -> Party,
    ): CompletableFuture<*> =
        hub.database.run { hub.parties.join(it) }.thenAccept { party ->
            news.changed(party)
            news.tell(party.ids, "party.joined", party.members.first { it.id == player.uniqueId })
        }

    private fun list(player: Player): CompletableFuture<*> =
        of(player).thenCompose { party ->
            hub.names.of(party.members).thenCombine(hub.places.names()) { names, servers ->
                player.sendMessage(hub.texts.line("party.list", "members" to party.members.size))
                // The owner first, the others as they came.
                party.members.sortedBy { it.id != party.owner }.forEach {
                    player.sendMessage(row(party, it, names.getValue(it.id), servers))
                }
                party.code.ifPresent { player.sendMessage(hub.texts.of("party.list.code", "code" to it)) }
            }
        }

    private fun row(
        party: Party,
        member: Person,
        name: Component,
        servers: Map<String, String>,
    ): Component {
        val kind = if (member.id == party.owner) "owner" else "member"
        val where = member.serverId.map { servers[it] ?: it }.orElse(null)
        return if (where == null) {
            hub.texts.of("party.list.$kind.away", "player" to name)
        } else {
            hub.texts.of("party.list.$kind", "player" to name, "server" to where)
        }
    }

    private fun leave(player: Player): CompletableFuture<*> =
        hub.database.run { hub.parties.leave(it, player.uniqueId) }.thenAccept {
            player.sendMessage(hub.texts.line("party.you-left"))
            news.parted(it, "party.left")
        }

    /** After a round that kept them, or whenever somebody wants to catch up. */
    private fun follow(player: Player): CompletableFuture<*> =
        of(player).thenCompose { party ->
            if (party.owner == player.uniqueId) throw Refusal(Reason.YOURSELF)
            val owner = party.members.first { it.id == party.owner }
            val server = owner.serverId.orElseThrow { Refusal(Reason.OFFLINE) }
            if (server == player.serverId) throw Refusal(Reason.SAME_SERVER)
            hub.ogcloud.transferPlayer(player.uniqueId, server)
        }

    private fun kick(
        player: Player,
        name: String,
    ): CompletableFuture<*> =
        about(name) { connection, member -> hub.parties.kick(connection, player.uniqueId, member.id) }.thenAccept {
            hub.voice.say(it.gone.id, "party.you-were-kicked")
            news.parted(it, "party.kicked")
        }

    private fun promote(
        player: Player,
        name: String,
    ): CompletableFuture<*> =
        about(name) { connection, member -> hub.parties.promote(connection, player.uniqueId, member.id) }.thenAccept {
            news.changed(it)
            news.owns(it)
        }

    private fun disband(player: Player): CompletableFuture<*> =
        hub.database.run { hub.parties.disband(it, player.uniqueId) }.thenAccept {
            news.changed(it)
            hub.voice.say(it.ids, "party.disbanded")
        }

    private fun open(player: Player): CompletableFuture<*> =
        hub.database.run { hub.parties.open(it, player.uniqueId) }.thenAccept {
            news.changed(it)
            player.sendMessage(
                hub.texts.line(
                    "party.public",
                    "code" to it.code.orElseThrow(),
                    "announce" to hub.texts.button("party.button.announce", "/party announce"),
                ),
            )
        }

    private fun close(player: Player): CompletableFuture<*> =
        hub.database.run { hub.parties.close(it, player.uniqueId) }.thenAccept {
            player.sendMessage(hub.texts.line("party.private"))
        }

    /** To everybody on the owner's server, whichever proxies they came through. */
    private fun announce(player: Player): CompletableFuture<*> =
        of(player).thenCombine(hub.names.of(player.uniqueId, player.username)) { party, name ->
            if (party.owner != player.uniqueId) throw Refusal(Reason.NOT_PARTY_OWNER)
            val code = party.code.orElseThrow { Refusal(Reason.PARTY_IS_PRIVATE) }
            val server = player.serverId ?: throw Refusal(Reason.OFFLINE)
            val now = hub.clock.instant()
            if (quietUntil.getOrDefault(party.id, now) > now) throw Refusal(Reason.ANNOUNCED_ALREADY)
            quietUntil[party.id] = now + QUIET
            hub.voice.announce(
                server,
                hub.texts.line(
                    "party.announcement",
                    "player" to name,
                    "members" to party.members.size,
                    "join" to hub.texts.button("party.button.join", "/party join $code"),
                ),
            )
        }

    private fun of(player: Player): CompletableFuture<Party> =
        hub.database.run { hub.parties.of(it, player.uniqueId) ?: throw Refusal(Reason.NO_PARTY) }

    private fun <T> about(
        name: String,
        work: (Connection, Person) -> T,
    ): CompletableFuture<T> = hub.database.run { work(it, hub.players.named(it, name)) }

    private fun friends(player: Player) =
        hub.database
            .run { hub.friends.of(it, player.uniqueId) }
            .thenApply { all -> all.filter(Person::online).map(Person::name) }

    private fun members(player: Player) = of(player).thenApply { it.members.map(Person::name) - player.username }

    companion object {
        const val PUBLIC = "network.party.public"
        private const val PLAYER = "<player>"

        /** Between two announcements of a party. */
        val QUIET: Duration = Duration.ofMinutes(1)
    }
}
