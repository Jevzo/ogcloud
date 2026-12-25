package io.ogwars.cloud.controller.consume

import io.ogwars.cloud.contracts.events.v1.ProxyPlayersSnapshot
import io.ogwars.cloud.contracts.isPlayerName
import io.ogwars.cloud.contracts.toInstant
import io.ogwars.cloud.controller.login.LoginResolver
import io.ogwars.cloud.domain.session.PlayerSession
import io.ogwars.cloud.domain.store.SessionStore
import io.ogwars.cloud.domain.store.allOnline
import io.ogwars.cloud.messaging.NonRetryableEventException
import io.ogwars.cloud.messaging.toUuid
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * `ogcloud.player.snapshot`, every 60 s and after a reconnect (D-0130), so lost joins, switches and leaves heal: a
 * listed player without a session gets one back, one on another server than their session says is put there, and an
 * unlisted session of that proxy is dropped. What changed within [GRACE] before the snapshot stands.
 */
@Component
class PlayerSnapshotHandler(
    private val sessions: SessionStore,
    private val logins: LoginResolver,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun handle(snapshot: ProxyPlayersSnapshot) {
        val proxy = snapshot.proxyId.toUuid("proxy_id")
        val takenAt = snapshot.metadata.occurredAt.toInstant()
        val cutoff = takenAt.minus(GRACE)
        val listed = snapshot.playersList.associateBy { it.playerUuid.toUuid("player_uuid") }
        snapshot.playersList.find { !isPlayerName(it.playerName) }?.let {
            throw NonRetryableEventException("Proxy $proxy names ${it.playerUuid} in a way no player is called")
        }
        listed.forEach { (player, entry) ->
            val server = entry.serverId.takeIf(String::isNotEmpty)?.toUuid("server_id")
            val session = sessions.get(player)
            if (session == null) {
                // Leaves come on another topic, so they may overtake the snapshot.
                val leftSince = sessions.leftAt(player)?.isBefore(takenAt) == false
                if (!leftSince && logins.restore(player, entry.playerName, proxy, server, takenAt)) {
                    log.info("Restored the lost session of {} on proxy {}", player, proxy)
                }
            } else if (server != null && session.value.missedSwitch(proxy, server, cutoff)) {
                val corrected = session.value.copy(serverId = server, serverSince = takenAt)
                // A session that changed meanwhile is left to the next snapshot.
                if (sessions.compareAndSet(session.revision, corrected)) {
                    log.info("Put the session of {} on server {}, where proxy {} has them", player, server, proxy)
                }
            }
        }
        sessions
            .allOnline()
            .filter { it.proxyId == proxy && it.playerUuid !in listed && it.connectedAt.isBefore(cutoff) }
            .forEach { stale ->
                val current = sessions.get(stale.playerUuid) ?: return@forEach
                // Removal is conditional on the revision read, so a reconnect in between survives (D-0069).
                val stillStale = current.value.proxyId == proxy && current.value.connectedAt.isBefore(cutoff)
                if (stillStale && sessions.remove(current)) {
                    log.info("Dropped the stale session of {} on proxy {}", stale.playerUuid, proxy)
                }
            }
    }

    private fun PlayerSession.missedSwitch(
        proxy: UUID,
        server: UUID,
        cutoff: Instant,
    ) = proxyId == proxy && serverId != server && (serverSince ?: connectedAt).isBefore(cutoff)

    private companion object {
        /**
         * The proxy's player list runs behind what it reports: a session is written while the proxy still holds the
         * login, which resolves within its 5-second query deadline, and a switch is reported just before the list
         * shows it. The next snapshot comes after 60 seconds.
         */
        val GRACE: Duration = Duration.ofSeconds(30)
    }
}
