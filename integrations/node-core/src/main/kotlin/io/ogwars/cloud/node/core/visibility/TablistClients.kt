package io.ogwars.cloud.node.core.visibility

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Whom each client's tablist holds, on servers that tell everybody about every entry (D-0363): a client hears nothing
 * of a hidden player, but that somebody it knew is gone. Safe on any thread.
 */
class TablistClients(
    private val visibility: Visibility,
) {
    enum class News { ADDED, CHANGED, REMOVED }

    private val held = ConcurrentHashMap<Any, MutableSet<UUID>>()

    /** Whether [connection], on which [viewer] plays, may be told this of [player]. */
    fun hears(
        connection: Any,
        viewer: UUID,
        player: UUID,
        news: News,
    ): Boolean {
        val here = held.computeIfAbsent(connection) { ConcurrentHashMap.newKeySet() }
        val sees = visibility.sees(viewer, player)
        return when (news) {
            News.ADDED -> sees.also { if (it) here += player }
            News.CHANGED -> player in here || sees
            News.REMOVED -> here.remove(player) || sees
        }
    }

    fun gone(connection: Any) {
        held.remove(connection)
    }
}
