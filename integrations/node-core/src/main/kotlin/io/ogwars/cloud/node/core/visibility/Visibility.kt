package io.ogwars.cloud.node.core.visibility

import io.ogwars.cloud.contracts.PermissionNodes
import io.ogwars.cloud.node.core.permission.PermissionCache
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Who is hidden from whom in game (D-0363): only the team, the holders of `ogcloud.mod.vanish`, sees a moderator who
 * hides, for as long as they hold it themselves. The newest word counts: that of their profile, or what a login or a
 * transfer said ahead of it. Safe on any thread, and cheap, since servers ask for every packet.
 */
class Visibility(
    private val permissions: PermissionCache,
) {
    // By which version of their profile somebody is hidden, where that may not be here yet. It outlives their leaving,
    // which a new login of the same player may overtake; every login says it anew.
    private val ahead = ConcurrentHashMap<UUID, Long>()

    fun hide(
        player: UUID,
        since: Long,
    ) {
        ahead.merge(player, since, ::maxOf)
    }

    /** Nothing but their profile hides them. */
    fun forget(player: UUID) {
        ahead.remove(player)
    }

    fun isHidden(player: UUID): Boolean {
        val since = ahead[player]
        val profile = permissions.rank(player)?.profile ?: return since != null
        val saidSince = since != null && (profile.elsewhere || since > profile.version)
        return (profile.hidden || saidSince) && isTeam(player)
    }

    /** The version that hid [player], for the server they go to next; null while everybody sees them. */
    fun hiddenSince(player: UUID): Long? {
        if (!isHidden(player)) return null
        return maxOf(ahead[player] ?: 0, permissions.rank(player)?.profile?.version ?: 0)
    }

    fun sees(
        viewer: UUID,
        player: UUID,
    ): Boolean = viewer == player || !isHidden(player) || isTeam(viewer)

    /** Whether [player] sees those who hide, and may do so. */
    fun isTeam(player: UUID): Boolean = permissions.rank(player)?.grants(PermissionNodes.MOD_VANISH) == true
}
