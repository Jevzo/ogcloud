package io.ogwars.cloud.controller.lifecycle

import io.ogwars.cloud.controller.CONTROLLER
import io.ogwars.cloud.controller.kube.PodGateway
import io.ogwars.cloud.controller.kube.PodLayout
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.server.DrainAction
import io.ogwars.cloud.domain.server.GameState
import io.ogwars.cloud.domain.server.GameStateAction
import io.ogwars.cloud.domain.server.GracefulStopAction
import io.ogwars.cloud.domain.server.LifecyclePolicy
import io.ogwars.cloud.domain.server.Server
import io.ogwars.cloud.domain.server.ServerState
import io.ogwars.cloud.domain.server.ServerTransitions
import io.ogwars.cloud.domain.server.ServerVitals
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.NetworkSettingsStore
import io.ogwars.cloud.domain.store.ServerStateStore
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** How a server ended. */
enum class PodEnd {
    /** The container exited cleanly, or its pod was deleted, evicted or never got its node and files. */
    STOPPED,

    /** The server failed by itself; before RUNNING this counts towards the crash-loop breaker (D-0324). */
    FAILED,
}

/**
 * The server state machine applied to live state. Every replica may call it: compare-and-set makes a repeated or
 * concurrent call a no-op, and every real change is published once as `ServerLifecycleChanged`.
 */
@Service
class LifecycleService(
    private val servers: ServerStateStore,
    private val groups: GroupStore,
    private val network: NetworkSettingsStore,
    private val pods: PodGateway,
    private val events: ServerEvents,
    private val breaker: CrashLoopBreaker,
    private val policy: LifecyclePolicy,
    private val clock: Clock,
) {
    private val updater = ServerUpdater(servers)
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Records a new server; the provisioner creates its pod. A repeated request returns the existing server. A STATIC
     * group never gets a second server while one exists, whoever asks (autoscaler, command, job); that returns null.
     */
    fun request(
        id: UUID,
        groupId: GroupId,
        groupType: GroupType,
        profileId: String,
        actor: Actor,
    ): Server? {
        val server = Server(id, groupId, groupType, profileId, ServerState.REQUESTED, clock.instant())
        val created = if (groupType == GroupType.STATIC) servers.createAlone(server) else servers.create(server)
        if (!created) return servers.get(id)?.value
        events.stateChanged(ServerChange(server, server), actor, "requested")
        return server
    }

    /** Puts a server rebuilt from its pod back into live state; false when a record exists meanwhile. */
    fun restore(server: Server): Boolean {
        if (!servers.create(server)) return false
        events.stateChanged(ServerChange(server, server), CONTROLLER, "restored from its pod")
        return true
    }

    /** The provisioner created the pod. */
    fun podCreated(id: UUID) = transition(id, CONTROLLER, "pod created") { it.moveTo(ServerState.PREPARING) }

    /** The server container runs at [host]; plugins report RUNNING through their first heartbeat. */
    fun podStarted(
        id: UUID,
        host: String,
    ) = transition(id, CONTROLLER, "container started") {
        it.moveTo(ServerState.STARTING)?.copy(host = host, port = PodLayout.MINECRAFT_PORT)
    }

    /** [gameState] is null when the node does not say; a DYNAMIC server's heals what a lost report left (D-0326). */
    fun heartbeat(
        id: UUID,
        players: Int,
        maxPlayers: Int,
        at: Instant,
        gameState: GameState? = null,
        vitals: ServerVitals? = null,
    ) {
        val seenAt = notAhead(at)
        val change =
            updater.update(id) { server ->
                // Heartbeats on a partition stay ordered, but a redelivered old one must not roll the counts back.
                if (server.lastHeartbeatAt?.isAfter(seenAt) == true) return@update null
                val alive =
                    if (server.state ==
                        ServerState.STARTING
                    ) {
                        server.transitionTo(ServerState.RUNNING, seenAt)
                    } else {
                        server
                    }
                alive
                    .takeIf { it.state == ServerState.RUNNING || it.state == ServerState.DRAINING }
                    ?.copy(players = players, maxPlayers = maxPlayers, lastHeartbeatAt = seenAt, vitals = vitals)
            } ?: return
        val (before, server) = change
        if (before.state != server.state) {
            events.stateChanged(change, CONTROLLER, "first heartbeat")
            if (!before.isRestored) breaker.started(server.groupId)
        }
        if (gameState != null && policy.isNews(server, gameState)) gameStateChanged(id, gameState, seenAt)
    }

    /** A DYNAMIC game reported its state [at]; ENDING sends the players away and drains the server. */
    fun gameStateChanged(
        id: UUID,
        newState: GameState,
        at: Instant,
    ) {
        val seenAt = notAhead(at)
        val server = servers.get(id)?.value ?: return
        when (policy.gameStateAction(server, newState)) {
            GameStateAction.IGNORE -> {}

            GameStateAction.UPDATE -> {
                record(id, newState, seenAt)
            }

            GameStateAction.END_GAME -> {
                endGame(server, seenAt)
            }
        }
    }

    /** A gateway whose clock is ahead must not make every later report look old. */
    private fun notAhead(at: Instant) = minOf(at, clock.instant())

    // Heartbeats and reports travel on topics of their own, so an older one may come last.
    private fun record(
        id: UUID,
        gameState: GameState,
        at: Instant,
    ): ServerChange? =
        updater.update(id) { server ->
            server
                .takeIf { it.gameState != gameState && it.gameStateAt?.isAfter(at) != true }
                ?.copy(gameState = gameState, gameStateAt = at)
        }

    // A server that still runs although its end is recorded: an earlier try failed, perhaps before the transfer.
    private fun endGame(
        server: Server,
        at: Instant,
    ) {
        val news = record(server.id, GameState.ENDING, at) != null
        val current = servers.get(server.id)?.value ?: return
        if (current.gameState != GameState.ENDING) return
        if (news || current.state == ServerState.RUNNING) {
            val target = policy.transferTarget(server, network.load().value.defaultGroupId)
            events.transferPlayers(server.id, target)
        }
        drain(server.id, CONTROLLER, "game ended")
    }

    /** Graceful: running servers drain first, pending ones stop at once. */
    fun stop(
        id: UUID,
        actor: Actor,
        reason: String,
    ) {
        val server = servers.get(id)?.value ?: return
        when (policy.gracefulStopAction(server)) {
            GracefulStopAction.DRAIN -> drain(id, actor, reason)
            GracefulStopAction.STOP_NOW -> stopNow(id, actor, reason)
            GracefulStopAction.IGNORE -> Unit
        }
    }

    /**
     * [scaledDown] drains are the autoscaler's, which may take them back. Anybody else's stays, also when it comes on
     * top of one of the autoscaler's (D-0324).
     */
    fun drain(
        id: UUID,
        actor: Actor,
        reason: String,
        scaledDown: Boolean = false,
    ) {
        val server = servers.get(id)?.value ?: return
        // A server whose group was deleted has nowhere to drain to.
        val group = groups.find(server.groupId)?.value
        when (if (group == null) DrainAction.STOP_NOW else policy.drainAction(server, group)) {
            DrainAction.STOP_NOW -> stopNow(id, actor, reason)
            DrainAction.DRAIN -> startDraining(id, actor, reason, scaledDown)
            DrainAction.IGNORE -> Unit
        }
    }

    private fun startDraining(
        id: UUID,
        actor: Actor,
        reason: String,
        scaledDown: Boolean,
    ) {
        val change =
            updater.update(id) { server ->
                if (server.state == ServerState.DRAINING) {
                    server.takeIf { it.scaledDown && !scaledDown }?.copy(scaledDown = false)
                } else {
                    server.moveTo(ServerState.DRAINING)?.copy(scaledDown = scaledDown)
                }
            } ?: return
        if (change.before.state != change.after.state) events.stateChanged(change, actor, reason)
    }

    fun undrain(
        id: UUID,
        actor: Actor,
        reason: String,
    ) = transition(id, actor, reason) { it.takeIf(Server::scaledDown)?.moveTo(ServerState.RUNNING) }

    /** Deletes the pod with [grace], or its own, in which a STATIC server saves its files (D-0042). */
    fun stopNow(
        id: UUID,
        actor: Actor,
        reason: String,
        grace: Duration? = null,
    ) = terminate(id, actor, reason, grace)

    /**
     * Ends the server at once. Kubernetes forgets a pod deleted without any grace while its containers still run, and a
     * STATIC group's next server would then start on the volume the old one is writing to.
     */
    fun kill(
        id: UUID,
        actor: Actor,
        reason: String,
    ) = terminate(id, actor, reason, grace = KILL_GRACE)

    /**
     * The pod is gone or finished: the server becomes STOPPED and leaves live state. Only a pod that failed on its own
     * before running counts as a crash, even if its container got as far as starting; one we stopped (STOPPING) does
     * not, nor one that ran before its record was lost.
     */
    fun podEnded(
        id: UUID,
        end: PodEnd,
        reason: String,
    ) {
        val change =
            updater.update(id) { server ->
                val stopping = if (server.state == ServerState.STOPPING) server else server.moveTo(ServerState.STOPPING)
                stopping?.transitionTo(ServerState.STOPPED, clock.instant())
            } ?: return forgetStopped(id)
        servers.delete(change.after)
        events.stateChanged(change, CONTROLLER, reason)
        val before = change.before
        // Its pod is deleted next, logs and all, so this line is what is left of why it went.
        if (before.state != ServerState.STOPPING) {
            log.warn(
                "Server {} of group {} ended on its own while {}: {}",
                before.id,
                before.groupId,
                before.state,
                reason,
            )
        }
        if (end == PodEnd.FAILED && before.state in FAILED_START_STATES && !before.isRestored) {
            breaker.recordFailure(before.groupId, before.id, reason)
        }
    }

    // Ending a server is two writes; one that got only the first would keep its STATIC group from starting another.
    private fun forgetStopped(id: UUID) {
        servers
            .get(id)
            ?.value
            ?.takeIf { it.state == ServerState.STOPPED }
            ?.let(servers::delete)
    }

    private fun terminate(
        id: UUID,
        actor: Actor,
        reason: String,
        grace: Duration?,
    ) {
        val change =
            transition(id, actor, reason) {
                it.takeUnless { s -> s.state == ServerState.STOPPED }?.moveTo(ServerState.STOPPING)
            }
                ?: servers
                    .get(id)
                    ?.value
                    ?.takeIf { it.state == ServerState.STOPPING }
                    ?.let { ServerChange(it, it) }
                ?: return
        pods.delete(change.after.podName, grace)
        // Nothing runs yet, so nothing has to end; the provisioner removes a pod it is creating right now.
        if (change.before.state == ServerState.REQUESTED) podEnded(id, PodEnd.STOPPED, reason)
    }

    private fun transition(
        id: UUID,
        actor: Actor,
        reason: String,
        change: (Server) -> Server?,
    ): ServerChange? = updater.update(id, change)?.also { events.stateChanged(it, actor, reason) }

    private fun Server.moveTo(target: ServerState): Server? =
        if (state ==
            target
        ) {
            null
        } else {
            takeIf { ServerTransitions.isAllowed(state, target) }?.transitionTo(target, clock.instant())
        }

    private companion object {
        val KILL_GRACE: Duration = Duration.ofSeconds(1)

        /** States a server is in until its first heartbeat: an exit from any of them is a failed start. */
        val FAILED_START_STATES = setOf(ServerState.REQUESTED, ServerState.PREPARING, ServerState.STARTING)
    }
}
