package io.ogwars.cloud.sdk

import java.util.UUID
import java.util.concurrent.CompletableFuture

/**
 * Mutes, punishments and cases for the team, for plugins such as an anticheat or a chat bridge. A proxy may ask about
 * anyone, a backend only about a player on it. The futures fail with [OgCloudException] when that is not allowed, and when
 * this node asks too often or is not connected; if the connection broke meanwhile, OgCloud may have taken it all the same.
 */
interface Moderation {
    /**
     * Whether a player who is online is muted right now. This node knows it soon after they came, and the answer is there
     * at once from then on. Fails with [OgCloudException] for a player whom OgCloud has not seen for a while.
     */
    fun isMuted(player: UUID): CompletableFuture<Boolean>

    /**
     * Whether what a player on this node is about to say in a chat of the plugin's own may go out. While they are muted
     * or one of the network's chat rules holds [text] back it may not, and OgCloud tells them why. Ask once for each
     * message, since a rule counts them. [to] tells apart who reads it, such as a friend's name: the same words to
     * somebody else are no repetition.
     */
    fun mayWrite(
        player: UUID,
        text: String,
        to: String,
    ): CompletableFuture<Boolean>

    /**
     * Punishes by the punishment template of this name, whose steps decide how long. Fails with [OgCloudException] for a
     * template nobody made and for a protected player who is online; a blank name throws IllegalArgumentException.
     * Completes once OgCloud took it. Nothing happens then while a punishment by the same template runs already, when the
     * player left before a kick, and to a protected player who is offline.
     */
    fun punish(
        player: UUID,
        template: String,
    ): CompletableFuture<Void>

    /**
     * Opens a case about the player for the team, or adds to the one that is open, for a [reason] in the plugin's own
     * words. It is one line of up to 100 characters without '§' or anything invisible, or this throws
     * IllegalArgumentException. On one case the same reason counts once, and a group's plugins 10 times at most.
     */
    fun report(
        player: UUID,
        reason: String,
    ): CompletableFuture<Void>
}
