package io.ogwars.cloud.controller.consume

import io.ogwars.cloud.contracts.events.v1.GameStateChanged
import io.ogwars.cloud.contracts.events.v1.NodeHeartbeat
import io.ogwars.cloud.contracts.events.v1.PlayerActivity
import io.ogwars.cloud.contracts.events.v1.PlayerActivity.ActivityCase
import io.ogwars.cloud.contracts.toInstant
import io.ogwars.cloud.controller.lifecycle.LifecycleService
import io.ogwars.cloud.controller.lifecycle.ServerEvents
import io.ogwars.cloud.domain.server.ServerVitals
import io.ogwars.cloud.domain.store.SessionStore
import io.ogwars.cloud.livestate.toDomain
import io.ogwars.cloud.messaging.NonRetryableEventException
import io.ogwars.cloud.messaging.toUuid
import org.springframework.stereotype.Component
import java.time.Duration

/** `ogcloud.node.heartbeat`: player counts, vitals and liveness; the first heartbeat makes a server RUNNING. */
@Component
class HeartbeatHandler(
    private val lifecycle: LifecycleService,
) {
    fun handle(heartbeat: NodeHeartbeat) {
        lifecycle.heartbeat(
            heartbeat.serverId.toUuid("server_id"),
            heartbeat.players,
            heartbeat.maxPlayers,
            heartbeat.metadata.occurredAt.toInstant(),
            heartbeat.gameState.toDomain(),
            heartbeat.vitals().takeIf { it.isPlausible },
        )
    }

    private fun NodeHeartbeat.vitals() =
        ServerVitals(
            if (hasTps()) tps else null,
            // 0 while there was nothing to measure.
            mspt.takeIf { it > 0 },
            memoryUsedBytes,
            memoryMaxBytes,
        )
}

/** `ogcloud.server.gamestate` from DYNAMIC servers. */
@Component
class GameStateHandler(
    private val lifecycle: LifecycleService,
) {
    fun handle(event: GameStateChanged) {
        val state =
            event.gameState.toDomain()
                ?: throw NonRetryableEventException("Game state of ${event.serverId} is unspecified")
        lifecycle.gameStateChanged(event.serverId.toUuid("server_id"), state, event.metadata.occurredAt.toInstant())
    }
}

/**
 * `ogcloud.player.activity`: keeps sessions on the right server. Login resolution writes the session on connect
 * (T-0207); a switch or disconnect counts only while it still belongs to that proxy, so a reconnect elsewhere survives
 * (D-0069).
 */
@Component
class PlayerActivityHandler(
    private val sessions: SessionStore,
    private val events: ServerEvents,
) {
    fun handle(activity: PlayerActivity) {
        val player = activity.playerUuid.toUuid("player_uuid")
        when (activity.activityCase) {
            ActivityCase.SWITCHED -> {
                val target = activity.switched.toServerId.toUuid("to_server_id")
                // Empty from a gateway of the previous release.
                val proxy =
                    activity.switched.proxyId
                        .ifEmpty { null }
                        ?.toUuid("proxy_id")
                repeat(MAX_ATTEMPTS) {
                    val session = sessions.get(player) ?: return
                    if (session.value.serverId == target || (proxy != null && session.value.proxyId != proxy)) return
                    val switched =
                        session.value.copy(serverId = target, serverSince = activity.metadata.occurredAt.toInstant())
                    if (sessions.compareAndSet(session.revision, switched)) return
                }
                throw IllegalStateException("Session of $player kept changing; retrying the switch")
            }

            ActivityCase.DISCONNECTED -> {
                val proxy = activity.disconnected.proxyId.toUuid("proxy_id")
                val leftAt = activity.metadata.occurredAt.toInstant()
                sessions.markLeft(player, leftAt)
                val session = sessions.get(player) ?: return
                // A login writes its session at once, so an older connection through the same proxy may end after it.
                val newer = session.value.connectedAt.isAfter(leftAt.plus(CLOCK_SKEW))
                if (session.value.proxyId == proxy && !newer) sessions.remove(session)
            }

            ActivityCase.CONNECTED -> {
                val session = sessions.get(player)?.value ?: return
                if (session.proxyId == activity.connected.proxyId.toUuid("proxy_id")) {
                    session.replacedProxyIds.forEach { events.loginReplaced(player, it) }
                }
            }

            ActivityCase.ACTIVITY_NOT_SET, null -> {
                throw NonRetryableEventException("Activity of $player carries no activity")
            }
        }
    }

    private companion object {
        const val MAX_ATTEMPTS = 10

        // The controller stamps the login, the gateway the end; nobody is back within a second.
        val CLOCK_SKEW: Duration = Duration.ofSeconds(1)
    }
}
