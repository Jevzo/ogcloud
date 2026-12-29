package io.ogwars.cloud.controller.readmodel

import io.ogwars.cloud.contracts.node.v1.PlayerProfile
import io.ogwars.cloud.domain.permission.PlayerRank
import io.ogwars.cloud.domain.player.Player
import io.ogwars.cloud.domain.session.PlayerSession
import io.ogwars.cloud.domain.store.PermissionGroupStore
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.PunishmentStore
import io.ogwars.cloud.domain.store.ReadModelKind
import io.ogwars.cloud.domain.store.ReadModelStore
import io.ogwars.cloud.domain.store.SessionStore
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * One path for whatever changes what a player may do (a rank by an admin, its expiry, the re-enable sync, a mute or a ban):
 * read model, session, then broadcast.
 */
@Component
class PlayerPermissions(
    private val players: PlayerStore,
    private val permissionGroups: PermissionGroupStore,
    private val punishments: PunishmentStore,
    private val sessions: SessionStore,
    private val readModels: ReadModelStore,
    private val broadcasts: NodeBroadcasts,
    private val clock: Clock,
) {
    fun publish(playerUuid: UUID) {
        players.find(playerUuid)?.let(::publish)
    }

    fun publish(player: Player) {
        readModels.writeProfile(profileOf(player))
        if (updateSession(player)) {
            broadcasts.playerPermissions(player.uuid.toString(), player.rank.groupId, player.rankVersion)
        }
    }

    /** A resync: writes the profile again and tells the proxy about a rank the session lacks (D-0100). */
    fun resync(session: PlayerSession) {
        val id = session.playerUuid.toString()
        val stored = readModels.get(ReadModelKind.PLAYER_PROFILE, id)
        val player = players.find(session.playerUuid) ?: return
        // Written also when it is the same, which keeps an online player's profile from expiring.
        val current = profileOf(player).toByteArray()
        readModels.replace(ReadModelKind.PLAYER_PROFILE, id, stored, current)
        if (session.rankVersion < player.rankVersion && updateSession(player)) {
            broadcasts.playerPermissions(id, player.rank.groupId, player.rankVersion)
        }
    }

    /** Resets an expired rank to the default group, unless an admin changed it since [now] was read. */
    fun expire(
        player: Player,
        now: Instant,
    ) {
        val defaultGroup = permissionGroups.findDefault().value.id
        val version = players.resetExpiredRank(player.uuid, defaultGroup, now) ?: return publish(player.uuid)
        publish(player.copy(rank = PlayerRank(player.uuid, defaultGroup, null), rankVersion = version))
    }

    private fun profileOf(player: Player): PlayerProfile {
        val now = clock.instant()
        return ReadModelMessages.playerProfile(player, punishments.running(player.uuid, now), now)
    }

    /** Online players only; true when the session now carries this rank, so their proxy must hear about it. */
    private fun updateSession(player: Player): Boolean {
        repeat(MAX_ATTEMPTS) {
            val session = sessions.get(player.uuid) ?: return false
            if (session.value.rankVersion >= player.rankVersion) return session.value.rankVersion == player.rankVersion
            val updated = session.value.copy(permissionGroupId = player.rank.groupId, rankVersion = player.rankVersion)
            if (sessions.compareAndSet(session.revision, updated)) return true
        }
        throw IllegalStateException("Session of ${player.uuid} kept changing")
    }

    private companion object {
        const val MAX_ATTEMPTS = 10
    }
}
