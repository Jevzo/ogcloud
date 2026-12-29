package io.ogwars.cloud.sdk

import java.util.UUID
import java.util.concurrent.CompletableFuture

/**
 * Mutes, punishments and cases for the team, for plugins such as an anticheat or a chat bridge. A proxy may ask about
 * anyone, a backend only about a player on it; the futures fail with [OgCloudException] when that is not allowed, this
 * node not connected or asked too often.
 */
interface Moderation {
    /**
     * Whether a player who is online is muted right now. For a player on this node the answer is there at once, so a chat
     * event need not wait for it.
     */
    fun isMuted(player: UUID): CompletableFuture<Boolean>

    /**
     * Punishes by the punishment template of this name, whose steps decide how long. Fails with [OgCloudException] for a
     * template nobody made and for a protected player. Completes once OgCloud took it: while a punishment by the same
     * template runs already, or the player left before a kick, nothing happens.
     */
    fun punish(
        player: UUID,
        template: String,
    ): CompletableFuture<Void>

    /**
     * Opens a case about the player for the team, or adds to the one that is open, for a [reason] in the plugin's own
     * words: one line of up to 100 characters, or this throws IllegalArgumentException. The same reason counts once a case.
     */
    fun report(
        player: UUID,
        reason: String,
    ): CompletableFuture<Void>
}
