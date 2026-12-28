package io.ogwars.cloud.node.core.moderation

import io.ogwars.cloud.node.core.permission.PermissionCache
import io.ogwars.cloud.node.core.state.NetworkState
import io.ogwars.cloud.text.RichText
import java.time.Clock
import java.util.UUID

/**
 * Keeps muted players from writing (D-0364). Servers ask it before they pass on what a player wrote: a proxy that held
 * a signed message back would lose the player. Safe on any thread.
 */
class MuteGuard(
    private val permissions: PermissionCache,
    private val network: NetworkState,
    private val texts: PunishmentTexts,
    private val clock: Clock,
) {
    /**
     * What a muted player who tries to write reads instead; null while they may write. Whoever has just come waits until
     * this server knows whether they are muted, but not through an outage.
     */
    fun refusal(player: UUID): RichText? {
        val profile = permissions.rank(player)?.profile
        return when {
            profile == null -> if (permissions.isAwaiting(player)) texts.notKnownYet() else null
            profile.hasMute() && profile.mute.runsAt(clock.instant()) -> texts.of(profile.mute, profile.playerName)
            else -> null
        }
    }

    /** The same for a command, with or without its slash; only those for talking are refused. */
    fun refusal(
        player: UUID,
        command: String,
    ): RichText? = if (isForTalking(command)) refusal(player) else null

    private fun isForTalking(command: String): Boolean {
        val typed = TypedCommand(command)
        val ownersList = network.settings.punishments.mutedCommandsList
        return typed.name in EVERYWHERE || typed.name in ownersList || typed.typed in ownersList
    }

    private companion object {
        /** What Minecraft itself has for talking, 1.8 included. */
        val EVERYWHERE = setOf("msg", "tell", "w", "me", "teammsg", "tm")
    }
}
