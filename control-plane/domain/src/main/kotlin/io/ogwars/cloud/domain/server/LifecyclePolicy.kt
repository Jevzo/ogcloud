package io.ogwars.cloud.domain.server

import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import java.time.Duration
import java.time.Instant

/** How long a server may stay in each state before the controller intervenes. */
data class LifecycleTimeouts(
    /** Servers queue for the provisioner's rate limit (D-0075). */
    val requested: Duration = Duration.ofMinutes(5),
    val preparing: Duration = Duration.ofMinutes(3),
    /** Many servers booting on one node take minutes; crashes are seen at once through the pod (D-0179). */
    val starting: Duration = Duration.ofMinutes(5),
    /** Well above what a node takes to notice a dead gateway and reconnect, about 35 seconds (D-0324). */
    val heartbeat: Duration = Duration.ofSeconds(90),
    val stopping: Duration = Duration.ofMinutes(3),
    /** After a drain timeout, players get this long to be transferred before a forced stop. */
    val transferGrace: Duration = Duration.ofSeconds(30),
) {
    /** The longest a requested server may take until it runs. */
    val untilRunning: Duration get() = requested + preparing + starting

    init {
        mapOf(
            "requested" to requested,
            "preparing" to preparing,
            "starting" to starting,
            "heartbeat" to heartbeat,
            "stopping" to stopping,
            "transferGrace" to transferGrace,
        ).forEach { (state, timeout) -> require(timeout.isPositive) { "The $state timeout must be positive" } }
    }
}

/** What the controller does with a server whose deadline passed. */
sealed interface OverdueAction {
    data object None : OverdueAction

    /** Never became healthy: delete the pod and forget the server. */
    data class CleanUp(
        val reason: String,
    ) : OverdueAction

    data class Stop(
        val reason: String,
        /** Nothing is heard of it any more, so it will hardly use the time it has for saving its files. */
        val isSilent: Boolean = false,
    ) : OverdueAction

    data class TransferPlayers(
        val target: TransferTarget,
    ) : OverdueAction
}

/** Where players go when their server stops; [Kick] disconnects them. */
sealed interface TransferTarget {
    data class ToGroup(
        val groupId: GroupId,
    ) : TransferTarget

    data object Kick : TransferTarget
}

class LifecyclePolicy(
    private val timeouts: LifecycleTimeouts = LifecycleTimeouts(),
) {
    /**
     * Checked on every sweep; every state except STOPPED has a deadline. [heartbeatsSince] is since when heartbeats
     * arrive, null while none do: a server's silence counts from there at the earliest, and not at all without it.
     */
    fun overdueAction(
        server: Server,
        group: Group,
        defaultGroupId: GroupId,
        now: Instant,
        heartbeatsSince: Instant?,
    ): OverdueAction {
        val inState = Duration.between(server.stateSince, now)
        return when (server.state) {
            ServerState.REQUESTED -> {
                cleanUpAfter(inState, timeouts.requested, "stuck in REQUESTED")
            }

            ServerState.PREPARING -> {
                cleanUpAfter(inState, timeouts.preparing, "stuck in PREPARING")
            }

            ServerState.STARTING -> {
                startCheck(server, now, heartbeatsSince)
            }

            ServerState.RUNNING -> {
                heartbeatCheck(server, now, heartbeatsSince)
            }

            // A draining server that stops heartbeating would otherwise never report an empty count.
            ServerState.DRAINING -> {
                heartbeatCheck(server, now, heartbeatsSince).takeUnless { it == OverdueAction.None }
                    ?: drainCheck(server, group, defaultGroupId, inState)
            }

            ServerState.STOPPING -> {
                cleanUpAfter(inState, timeouts.stopping, "pod did not terminate")
            }

            ServerState.STOPPED -> {
                OverdueAction.None
            }
        }
    }

    /** An empty server, or one of a group without drain timeout, stops at once; a draining one goes on draining. */
    fun drainAction(
        server: Server,
        group: Group,
    ): DrainAction =
        when {
            server.state == ServerState.DRAINING -> DrainAction.DRAIN
            server.state != ServerState.RUNNING -> DrainAction.IGNORE
            server.players == 0 || group.drainTimeout.isZero -> DrainAction.STOP_NOW
            else -> DrainAction.DRAIN
        }

    /** A graceful stop drains running servers and stops ones that never got players. */
    fun gracefulStopAction(server: Server): GracefulStopAction =
        when {
            server.state == ServerState.RUNNING || server.state == ServerState.DRAINING -> GracefulStopAction.DRAIN
            server.state.isPending -> GracefulStopAction.STOP_NOW
            else -> GracefulStopAction.IGNORE
        }

    /** What a reported game state does; one that comes too early arrives again with every heartbeat. */
    fun gameStateAction(
        server: Server,
        newState: GameState,
    ): GameStateAction {
        val live = server.state == ServerState.RUNNING || server.state == ServerState.DRAINING
        return when {
            server.groupType != GroupType.DYNAMIC -> GameStateAction.IGNORE
            newState == GameState.ENDING -> if (live) GameStateAction.END_GAME else GameStateAction.IGNORE
            live || server.state == ServerState.STARTING -> GameStateAction.UPDATE
            else -> GameStateAction.IGNORE
        }
    }

    /** Whether a heartbeat's game state asks for more than the record shows; a RUNNING server never got its end. */
    fun isNews(
        server: Server,
        reported: GameState,
    ): Boolean =
        gameStateAction(server, reported) != GameStateAction.IGNORE &&
            (reported != server.gameState || (reported == GameState.ENDING && server.state == ServerState.RUNNING))

    fun transferTarget(
        server: Server,
        defaultGroupId: GroupId,
    ): TransferTarget =
        when (server.groupType) {
            GroupType.PROXY -> TransferTarget.Kick
            GroupType.DYNAMIC, GroupType.STATIC -> TransferTarget.ToGroup(defaultGroupId)
        }

    private fun cleanUpAfter(
        inState: Duration,
        limit: Duration,
        reason: String,
    ): OverdueAction = if (inState > limit) OverdueAction.CleanUp(reason) else OverdueAction.None

    private fun startCheck(
        server: Server,
        now: Instant,
        heartbeatsSince: Instant?,
    ): OverdueAction =
        when {
            !silentFor(timeouts.starting, server.stateSince, now, heartbeatsSince) -> OverdueAction.None

            // It ran before and may hold a world, so it gets its grace period.
            server.isRestored -> OverdueAction.Stop("no heartbeat since its record was restored", isSilent = true)

            else -> OverdueAction.CleanUp("no heartbeat after start")
        }

    private fun heartbeatCheck(
        server: Server,
        now: Instant,
        heartbeatsSince: Instant?,
    ): OverdueAction {
        val lastSign = server.lastHeartbeatAt ?: server.stateSince
        return if (silentFor(timeouts.heartbeat, lastSign, now, heartbeatsSince)) {
            OverdueAction.Stop("no heartbeat for ${timeouts.heartbeat.seconds}s", isSilent = true)
        } else {
            OverdueAction.None
        }
    }

    private fun silentFor(
        limit: Duration,
        lastSign: Instant,
        now: Instant,
        heartbeatsSince: Instant?,
    ): Boolean = heartbeatsSince != null && Duration.between(maxOf(lastSign, heartbeatsSince), now) > limit

    private fun drainCheck(
        server: Server,
        group: Group,
        defaultGroupId: GroupId,
        inState: Duration,
    ): OverdueAction =
        when {
            server.players == 0 -> {
                OverdueAction.Stop("drained")
            }

            // Proxies only stop once empty; kicking a whole proxy is never automatic.
            server.groupType == GroupType.PROXY -> {
                OverdueAction.None
            }

            inState >= group.drainTimeout + timeouts.transferGrace -> {
                OverdueAction.Stop(
                    "drain timeout, transfer grace expired",
                )
            }

            inState >= group.drainTimeout -> {
                OverdueAction.TransferPlayers(transferTarget(server, defaultGroupId))
            }

            else -> {
                OverdueAction.None
            }
        }
}

enum class DrainAction { IGNORE, STOP_NOW, DRAIN }

enum class GracefulStopAction { IGNORE, DRAIN, STOP_NOW }

enum class GameStateAction { IGNORE, UPDATE, END_GAME }
