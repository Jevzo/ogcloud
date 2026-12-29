package io.ogwars.cloud.node.core.visibility

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** How a platform hides a player who is online. */
interface Curtain<P> {
    /** Takes [player] out of [viewer]'s sight, tablist included, or shows them again. */
    fun draw(
        viewer: P,
        player: P,
        seen: Boolean,
    )

    /** What goes with hiding: nobody bumps into [player], and nobody waits for them to sleep. */
    fun conceal(
        player: P,
        hidden: Boolean,
    )
}

/**
 * Keeps who sees whom on a server as [Visibility] has it, and remembers what it did: players whom a game hides are the
 * game's to show again. Safe on any thread.
 */
class Sight<P>(
    private val online: () -> Collection<P>,
    private val idOf: (P) -> UUID,
    private val visibility: () -> Visibility,
    private val curtain: Curtain<P>,
) {
    private data class Pair(
        val viewer: UUID,
        val player: UUID,
    )

    private val drawn = ConcurrentHashMap.newKeySet<Pair>()
    private val concealed = ConcurrentHashMap.newKeySet<UUID>()

    /** A new connection, for which the server remembers nothing. */
    fun joined(player: P) {
        forget(idOf(player))
        refresh(player)
    }

    /** What is known of [player] changed: who sees them, and whom they see. */
    fun refresh(player: P) {
        val id = idOf(player)
        val hidden = visibility().isHidden(id)
        if (if (hidden) concealed.add(id) else concealed.remove(id)) curtain.conceal(player, hidden)
        for (other in online()) {
            if (idOf(other) == id) continue
            draw(other, player)
            draw(player, other)
        }
    }

    private fun draw(
        viewer: P,
        player: P,
    ) {
        val pair = Pair(idOf(viewer), idOf(player))
        val seen = visibility().sees(pair.viewer, pair.player)
        if (if (seen) drawn.remove(pair) else drawn.add(pair)) curtain.draw(viewer, player, seen)
    }

    /** Hides those again whom somebody else showed, as [isSeen] finds, on servers that do not keep plugins apart. */
    fun repair(isSeen: (viewer: P, player: P) -> Boolean) {
        if (drawn.isEmpty()) return
        val here = online().associateBy(idOf)
        for (pair in drawn) {
            val viewer = here[pair.viewer] ?: continue
            val player = here[pair.player] ?: continue
            if (isSeen(viewer, player)) curtain.draw(viewer, player, false)
        }
    }

    fun forget(player: UUID) {
        concealed.remove(player)
        drawn.removeIf { it.viewer == player || it.player == player }
    }
}
