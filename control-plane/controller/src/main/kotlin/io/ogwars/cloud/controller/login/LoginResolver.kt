package io.ogwars.cloud.controller.login

import io.ogwars.cloud.contracts.PermissionNodes
import io.ogwars.cloud.contracts.node.v1.PlayerProfile
import io.ogwars.cloud.contracts.node.v1.ResolveLoginResponse
import io.ogwars.cloud.controller.consume.PlayerActivityHandler
import io.ogwars.cloud.controller.readmodel.ReadModelMessages
import io.ogwars.cloud.controller.readmodel.writeProfile
import io.ogwars.cloud.domain.permission.PermissionGroup
import io.ogwars.cloud.domain.permission.PlayerRank
import io.ogwars.cloud.domain.player.Player
import io.ogwars.cloud.domain.punishment.PunishmentKind
import io.ogwars.cloud.domain.punishment.inForce
import io.ogwars.cloud.domain.session.PlayerSession
import io.ogwars.cloud.domain.store.NetworkSettingsStore
import io.ogwars.cloud.domain.store.PermissionGroupStore
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.PunishmentStore
import io.ogwars.cloud.domain.store.ReadModelStore
import io.ogwars.cloud.domain.store.SessionStore
import io.ogwars.cloud.livestate.toProto
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * Decides a login on the controller, so the proxy waits for one answer instead of polling (v1): it refuses a banned
 * player, records any other, resolves their rank and writes the session. A reconnect replaces the session; the old proxy's late
 * disconnect then no longer matches it (D-0069), and a player still connected there is disconnected (D-0325).
 */
@Component
class LoginResolver(
    private val players: PlayerStore,
    private val permissionGroups: PermissionGroupStore,
    private val punishments: PunishmentStore,
    private val network: NetworkSettingsStore,
    private val sessions: SessionStore,
    private val readModels: ReadModelStore,
    private val clock: Clock,
) {
    fun resolve(
        playerUuid: UUID,
        name: String,
        proxyId: UUID,
    ): ResolveLoginResponse {
        val now = clock.instant()
        punishments.running(playerUuid, now).inForce(PunishmentKind.BAN, now)?.let { ban ->
            // Their name may have changed; but whoever was erased is stored again only once they are let in (D-0365).
            if (ban.playerName != null) rank(playerUuid, name, now)
            return ResolveLoginResponse
                .newBuilder()
                .setAllowed(false)
                .setBan(ban.toProto())
                .build()
        }
        val settings = network.load().value
        val (player, group) = rank(playerUuid, name, now)
        // With the permission system off, the proxy asks its own permission plugin for the bypass (ProxyRuntime.login).
        if (settings.maintenance && settings.permissionSystemEnabled &&
            !group.grants(PermissionNodes.MAINTENANCE_BYPASS)
        ) {
            return ResolveLoginResponse
                .newBuilder()
                .setAllowed(false)
                .setKickMessage(settings.maintenanceKickMessage)
                .build()
        }
        val session = PlayerSession(playerUuid, player.name, proxyId, null, group.id, player.rankVersion, now)
        sessions.put(session)?.let(::noteReplaced)
        return ResolveLoginResponse
            .newBuilder()
            .setAllowed(true)
            .setProfile(writeProfile(player, group, now))
            .build()
    }

    /**
     * Reopens the session of a player a proxy reports online although none is stored, e.g. after a lost login
     * or a Valkey failover (D-0130). The player is already in, so maintenance does not apply. False when a login
     * created a session meanwhile, which then stays.
     */
    fun restore(
        playerUuid: UUID,
        name: String,
        proxyId: UUID,
        serverId: UUID?,
        connectedAt: Instant,
    ): Boolean {
        val now = clock.instant()
        val (player, group) = rank(playerUuid, name, now)
        val session =
            PlayerSession(playerUuid, player.name, proxyId, serverId, group.id, player.rankVersion, connectedAt)
        if (!sessions.createIfAbsent(session)) return false
        writeProfile(player, group, now)
        return true
    }

    /** Records the player and resolves the rank that applies now. */
    private fun rank(
        playerUuid: UUID,
        name: String,
        now: Instant,
    ): Pair<Player, PermissionGroup> {
        val defaultGroup = permissionGroups.findDefault().value
        val seen = players.recordSeen(playerUuid, name, now, PlayerRank(playerUuid, defaultGroup.id, expiresAt = null))
        // Until the expiry loop persists it, an expired rank already counts as the default group.
        val expired = seen.rank.isExpired(now)
        val player = if (expired) seen.copy(rank = PlayerRank(playerUuid, defaultGroup.id, null)) else seen
        return player to (permissionGroups.find(player.rank.groupId)?.value ?: defaultGroup)
    }

    /**
     * Notes where [former] may still be connected. Those logins end once the new one is in ([PlayerActivityHandler]):
     * its proxy may still refuse it, and a login must not wait for Kafka.
     */
    private fun noteReplaced(former: PlayerSession) {
        val session = sessions.get(former.playerUuid) ?: return
        val others = former.replacedProxyIds + former.proxyId - session.value.proxyId
        if (others.isNotEmpty()) {
            sessions.compareAndSet(session.revision, session.value.copy(replacedProxyIds = others))
        }
    }

    /** The profile that counts for the session just written. */
    private fun writeProfile(
        player: Player,
        group: PermissionGroup,
        now: Instant,
    ): PlayerProfile {
        val ranked = player.copy(rank = player.rank.copy(groupId = group.id))
        // Read after the player, or a mute that comes between the two would be missing under the version it raised.
        val running = punishments.running(player.uuid, now)
        val read = ReadModelMessages.playerProfile(ranked, running, now)
        // Rank, mute and ban may change between this login's read and its session. Whoever changes one writes the profile
        // before looking for a session, so either they find this one, or their newer profile stands and counts here.
        return readModels.writeProfile(read).also { if (it.version > read.version) adoptRank(it) }
    }

    private fun adoptRank(profile: PlayerProfile) {
        repeat(MAX_ATTEMPTS) {
            val session = sessions.get(UUID.fromString(profile.playerUuid)) ?: return
            if (session.value.rankVersion >= profile.version) return
            val ranked =
                session.value.copy(permissionGroupId = profile.permissionGroupId, rankVersion = profile.version)
            if (sessions.compareAndSet(session.revision, ranked)) return
        }
    }

    private companion object {
        const val MAX_ATTEMPTS = 10
    }
}
