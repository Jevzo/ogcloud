package io.ogwars.cloud.examples.core.player

import io.ogwars.cloud.examples.api.Person
import io.ogwars.cloud.sdk.OgCloudNode
import io.ogwars.cloud.sdk.PlayerRank
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.MiniMessage
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

/** Players' names in the colours of their rank. OgCloud writes its ranks in tags that MiniMessage reads too. */
class Names(
    private val ogcloud: OgCloudNode,
    private val clock: Clock,
) {
    private val mini = MiniMessage.miniMessage()
    private val ranks = ConcurrentHashMap<UUID, Known>()

    fun of(person: Person): CompletableFuture<Component> = of(person.id, person.name)

    /** The name alone while OgCloud does not know the rank. */
    fun of(
        player: UUID,
        name: String,
    ): CompletableFuture<Component> = rank(player).thenApply { coloured(it, name) }

    fun of(people: Collection<Person>): CompletableFuture<Map<UUID, Component>> {
        val names = people.associate { it.id to of(it) }
        return CompletableFuture.allOf(*names.values.toTypedArray()).thenApply { names.mapValues { it.value.join() } }
    }

    /** A name as the tablist shows it, behind the prefix of the rank. */
    fun inTablist(
        player: UUID,
        name: String,
    ): CompletableFuture<Component> =
        rank(player).thenApply { rank ->
            Component.textOfChildren(mini.deserialize(rank?.tabPrefix.orEmpty()), coloured(rank, name))
        }

    /** The name of a player's rank, in the colours it gives their own. */
    fun ofRank(player: UUID): CompletableFuture<Component> = rank(player).thenApply { coloured(it, it?.name.orEmpty()) }

    /** Ranks nobody asked for lately. */
    fun cleanUp() {
        val now = clock.instant()
        ranks.values.removeIf { it.until <= now }
    }

    private fun coloured(
        rank: PlayerRank?,
        name: String,
    ): Component {
        val format = rank?.nameFormat?.takeIf { NAME in it } ?: NAME
        return mini.deserialize(format.replace(NAME, mini.escapeTags(name)))
    }

    private fun rank(player: UUID): CompletableFuture<PlayerRank?> {
        val now = clock.instant()
        return ranks
            .compute(player) { _, known ->
                known?.takeIf { it.until > now && !it.rank.isCompletedExceptionally }
                    ?: Known(ogcloud.rank(player), now + KNOWN_FOR)
            }!!
            .rank
            .handle { rank, _ -> rank?.orElse(null) }
    }

    private class Known(
        val rank: CompletableFuture<Optional<PlayerRank>>,
        val until: Instant,
    )

    private companion object {
        const val NAME = "{name}"
        val KNOWN_FOR: Duration = Duration.ofMinutes(1)
    }
}
