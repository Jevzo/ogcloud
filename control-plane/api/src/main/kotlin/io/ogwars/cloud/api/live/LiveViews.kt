package io.ogwars.cloud.api.live

import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.network.RoutingStrategy
import io.ogwars.cloud.domain.player.Player
import io.ogwars.cloud.domain.runtime.RuntimeProfile
import io.ogwars.cloud.domain.server.GameState
import io.ogwars.cloud.domain.server.Server
import io.ogwars.cloud.domain.server.ServerState
import io.ogwars.cloud.domain.server.ServerVitals
import io.ogwars.cloud.domain.session.PlayerSession
import io.swagger.v3.oas.annotations.media.Schema
import java.time.Instant
import java.util.UUID

data class ServerView(
    val id: UUID,
    /** The short name players see in game, e.g. lobby-789abc. */
    val displayName: String,
    val groupId: String,
    val groupType: GroupType,
    val profileId: String,
    /** The profile's server software and version, e.g. Paper 26.3. */
    val runtime: String,
    val state: ServerState,
    val stateSince: Instant,
    val players: Int,
    val maxPlayers: Int,
    val gameState: GameState?,
    val startedAt: Instant?,
    val lastHeartbeatAt: Instant?,
    /** From its last heartbeat; null while none came for 30 seconds, and once it stops. */
    val vitals: ServerVitalsView?,
)

data class ServerVitalsView(
    /** Ticks per second, 20 at best; null on a proxy, like [mspt]. */
    val tps: Double?,
    /** Milliseconds a tick takes; null too while none was measured. */
    val mspt: Double?,
    /** Java's heap. */
    val memoryUsedBytes: Long,
    val memoryMaxBytes: Long,
)

fun ServerVitals.toView() = ServerVitalsView(ticksPerSecond, millisPerTick, memoryUsedBytes, memoryMaxBytes)

fun Server.toView(now: Instant) =
    ServerView(
        id,
        displayName,
        groupId.value,
        groupType,
        profileId,
        RuntimeProfile.displayNameOf(profileId),
        state,
        stateSince,
        players,
        maxPlayers,
        gameState,
        startedAt,
        lastHeartbeatAt,
        currentVitals(now)?.toView(),
    )

data class RequestServerRequest(
    val groupId: String,
)

data class RequestedServer(
    val serverId: UUID,
)

data class SessionView(
    val proxyId: UUID,
    /** Null until the player reaches a backend. */
    val serverId: UUID?,
    val permissionGroupId: String,
    val connectedAt: Instant,
)

data class OnlinePlayerView(
    val uuid: UUID,
    val name: String,
    val session: SessionView,
)

fun PlayerSession.toView() =
    OnlinePlayerView(playerUuid, playerName, SessionView(proxyId, serverId, permissionGroupId, connectedAt))

data class PlayerView(
    val uuid: UUID,
    val name: String,
    val permissionGroupId: String,
    /** Null for a permanent rank. */
    val rankExpiresAt: Instant?,
    val firstSeenAt: Instant,
    val lastSeenAt: Instant,
    /** Present while the player is online. */
    val session: SessionView?,
)

fun Player.toView(session: PlayerSession?) =
    PlayerView(uuid, name, rank.groupId, rank.expiresAt, firstSeenAt, lastSeenAt, session?.toView()?.session)

@Schema(description = "Exactly one of `serverId` and `groupId`.", examples = ["""{"groupId": "lobby"}"""])
data class TransferRequest(
    val serverId: UUID?,
    val groupId: String?,
    @field:Schema(description = STRATEGY_DESCRIPTION)
    val routingStrategy: RoutingStrategy?,
) {
    fun auditDetails() = moveDetails(serverId?.toString(), groupId, routingStrategy, null)
}

@Schema(
    description = "Exactly one of `serverId`, `groupId` and `kickMessage`.",
    examples = ["""{"groupId": "lobby"}"""],
)
data class TransferAllRequest(
    val serverId: UUID?,
    val groupId: String?,
    @field:Schema(description = STRATEGY_DESCRIPTION)
    val routingStrategy: RoutingStrategy?,
    @field:Schema(description = "Disconnects them with this in-game text instead of moving them")
    val kickMessage: String?,
) {
    fun auditDetails() = moveDetails(serverId?.toString(), groupId, routingStrategy, kickMessage)
}

private const val STRATEGY_DESCRIPTION =
    "How a server of the group is picked; the network's own way when it is left out"

/** Where players went, for the audit log. */
fun moveDetails(
    serverId: String?,
    groupId: String?,
    routingStrategy: RoutingStrategy?,
    kickMessage: String?,
): Map<String, String> =
    listOf(
        "serverId" to serverId,
        "groupId" to groupId,
        "routingStrategy" to routingStrategy?.name,
        "kickMessage" to kickMessage,
    ).mapNotNull { (name, value) -> value?.let { name to it } }.toMap()

enum class CommandTarget {
    ALL,
    SERVER,
    GROUP,
}

data class ConsoleCommandRequest(
    val target: CommandTarget,
    @field:Schema(description = "The server's or the group's id; left out for `ALL`")
    val id: String?,
    val command: String,
)

data class PlayerSummary(
    val uuid: UUID,
    val name: String,
    val online: Boolean,
)

/** A section is null when the caller may not read that area (D-0101). */
data class SearchResult(
    val groups: List<String>?,
    val servers: List<ServerView>?,
    val players: List<PlayerSummary>?,
)
