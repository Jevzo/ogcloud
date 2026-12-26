package io.ogwars.cloud.domain.session

import java.time.Instant
import java.util.UUID

/** An online player: which proxy holds them, which server they are on, which rank applies. */
data class PlayerSession(
    val playerUuid: UUID,
    val playerName: String,
    val proxyId: UUID,
    /** Null until the player reaches a backend. */
    val serverId: UUID?,
    val permissionGroupId: String,
    val rankVersion: Long,
    val connectedAt: Instant,
    /** When [serverId] last changed; null while it dates from [connectedAt]. */
    val serverSince: Instant? = null,
    /** Other proxies that may still hold an earlier login, which ends once this one is in (D-0325). */
    val replacedProxyIds: Set<UUID> = emptySet(),
)
