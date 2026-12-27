package io.ogwars.cloud.domain.server

import io.ogwars.cloud.domain.common.compactHex
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import java.time.Instant
import java.util.UUID

enum class ServerState {
    REQUESTED,
    PREPARING,
    STARTING,
    RUNNING,
    DRAINING,
    STOPPING,
    STOPPED,
    ;

    /** Not yet able to take players, but counted as capacity on its way. */
    val isPending: Boolean get() = this == REQUESTED || this == PREPARING || this == STARTING
}

/** Only DYNAMIC servers have a game state. */
enum class GameState {
    LOBBY,
    INGAME,

    /** The game is over: players are moved away and the server drains. */
    ENDING,
}

data class Server(
    val id: UUID,
    val groupId: GroupId,
    val groupType: GroupType,
    val profileId: String,
    val state: ServerState,
    /** When the current [state] was entered; deadlines count from here. */
    val stateSince: Instant,
    val players: Int = 0,
    val maxPlayers: Int = 0,
    val gameState: GameState? = if (groupType == GroupType.DYNAMIC) GameState.LOBBY else null,
    /** When the server reported [gameState]; reports from before it are outdated. */
    val gameStateAt: Instant? = null,
    /** It drains because the autoscaler has too many, which alone may bring it back (D-0324). */
    val scaledDown: Boolean = false,
    val startedAt: Instant? = null,
    val lastHeartbeatAt: Instant? = null,
    /** From its last heartbeat (D-0355). */
    val vitals: ServerVitals? = null,
    /** Pod address, known once the pod is scheduled. */
    val host: String? = null,
    val port: Int? = null,
) {
    init {
        require(players >= 0 && maxPlayers >= 0) { "Server $id cannot hold $players of $maxPlayers players" }
    }

    /** Pod and proxy registration name; uses the full id, so group names may contain dashes. */
    val podName: String get() = "$groupId-${id.compactHex()}"

    /** Short name shown to players and in the dashboard; the id's random tail, as UUIDv7s start with the time. */
    val displayName: String get() = "$groupId-${id.compactHex().takeLast(DISPLAY_ID_LENGTH)}"

    /** Its record was lost and rebuilt from its pod, which had started before, and it has not reported since. */
    val isRestored: Boolean get() = state == ServerState.STARTING && startedAt?.isBefore(stateSince) == true

    /** Its [vitals] as of [now]: none once it stops, or while no heartbeat comes that would renew them. */
    fun currentVitals(now: Instant): ServerVitals? =
        vitals.takeIf {
            (state == ServerState.RUNNING || state == ServerState.DRAINING) &&
                lastHeartbeatAt?.isAfter(now.minus(ServerVitals.VALID_FOR)) == true
        }

    /** Moves to [target], or fails when the transition table does not allow it. */
    fun transitionTo(
        target: ServerState,
        at: Instant,
    ): Server {
        check(ServerTransitions.isAllowed(state, target)) { "Server $id cannot move from $state to $target" }
        return copy(
            state = target,
            stateSince = at,
            startedAt = if (target == ServerState.STARTING) at else startedAt,
            scaledDown = false,
        )
    }

    private companion object {
        const val DISPLAY_ID_LENGTH = 6
    }
}

object ServerTransitions {
    private val allowed: Map<ServerState, Set<ServerState>> =
        mapOf(
            ServerState.REQUESTED to setOf(ServerState.PREPARING, ServerState.STOPPING),
            ServerState.PREPARING to setOf(ServerState.STARTING, ServerState.STOPPING),
            ServerState.STARTING to setOf(ServerState.RUNNING, ServerState.STOPPING),
            ServerState.RUNNING to setOf(ServerState.DRAINING, ServerState.STOPPING),
            ServerState.DRAINING to setOf(ServerState.RUNNING, ServerState.STOPPING),
            ServerState.STOPPING to setOf(ServerState.STOPPED),
            ServerState.STOPPED to emptySet(),
        )

    fun isAllowed(
        from: ServerState,
        to: ServerState,
    ): Boolean = to in allowed.getValue(from)
}
