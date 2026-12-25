package io.ogwars.cloud.controller.lifecycle

import io.ogwars.cloud.controller.config.LifecycleProperties
import io.ogwars.cloud.controller.kube.PodGateway
import io.ogwars.cloud.controller.kube.PodLabels
import io.ogwars.cloud.controller.kube.PodObservation
import io.ogwars.cloud.controller.kube.PodRecovery
import io.ogwars.cloud.controller.leader.LeaderLoop
import io.ogwars.cloud.controller.leader.forEachGuarded
import io.ogwars.cloud.domain.runtime.RuntimeProfile
import io.ogwars.cloud.domain.server.Server
import io.ogwars.cloud.domain.server.ServerState
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.ServerStateStore
import io.ogwars.cloud.domain.store.SessionStore
import io.fabric8.kubernetes.api.model.Pod
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.util.UUID

/**
 * Repairs drift between live state and Kubernetes. It runs as soon as a replica becomes leader and then
 * periodically: orphan pods are adopted or deleted, servers whose pod vanished are ended, records of servers with a pod
 * are kept from expiring, sessions on a vanished proxy are dropped, and each pod's safe-to-evict annotation follows its
 * server's players (D-0047).
 */
@Component
class Reconciler(
    private val servers: ServerStateStore,
    private val sessions: SessionStore,
    private val groups: GroupStore,
    private val pods: PodGateway,
    private val lifecycle: LifecycleService,
    private val properties: LifecycleProperties,
    private val clock: Clock,
    private val meters: MeterRegistry,
) : LeaderLoop {
    private val log = LoggerFactory.getLogger(javaClass)

    override val name = "reconciler"
    override val interval: Duration get() = properties.reconcileInterval

    override fun runOnce() {
        // Records first, then pods: the provisioner creates a pod before it moves the server past REQUESTED.
        val records = servers.listAll().map { it.value }
        // A terminating pod still runs its server (grace period, STATIC push), so it counts as present; only pods
        // that are not terminating are adopted.
        val existingPods = pods.list()
        val podNames = existingPods.mapTo(HashSet()) { it.metadata.name }
        val (present, missing) = records.partition { it.podName in podNames }
        // Heartbeats renew a record too, but not while Kafka or the gateways are away for longer than it lives.
        servers.keepAlive(present)

        val recorded = records.mapTo(HashSet()) { it.id }
        val orphans =
            existingPods.filter {
                it.metadata.deletionTimestamp == null && PodObservation.serverId(it) !in recorded
            }
        val live = orphans.mapNotNullTo(recorded, PodObservation::serverId)
        orphans.forEachGuarded({ pod, e -> failed("pod ${pod.metadata.name}", e) }) { pod ->
            if (!adopt(pod)) live -= deleteOrphan(pod)
        }
        missing.filter { it.expectsPod() }.forEachGuarded({ server, e -> failed("server ${server.id}", e) }) { server ->
            endWithoutPod(server)
            live -= server.id
        }
        dropStaleSessions(live)
        val alive = existingPods.filter { it.metadata.deletionTimestamp == null }.associateBy { it.metadata.name }
        repeatLostStops(records, alive)
        keepEvictionInStep(records, alive)
    }

    /** A server is STOPPING before its pod is deleted; if that delete got lost, it would play on unlisted. */
    private fun repeatLostStops(
        records: List<Server>,
        alive: Map<String, Pod>,
    ) = records
        .filter { it.state == ServerState.STOPPING && it.podName in alive }
        .forEachGuarded({ server, e -> failed("pod ${server.podName}", e) }) { server ->
            log.info("Deleting pod {} again: its server is stopping", server.podName)
            pods.delete(server.podName)
            repaired(STOP_REPEATED)
        }

    private fun keepEvictionInStep(
        records: List<Server>,
        alive: Map<String, Pod>,
    ) {
        records
            .filter { it.state == ServerState.RUNNING || it.state == ServerState.DRAINING }
            .forEachGuarded({ server, e -> failed("pod ${server.podName}", e) }) { server ->
                val pod = alive[server.podName] ?: return@forEachGuarded
                val safe = server.players == 0
                if (pod.metadata.annotations?.get(PodLabels.SAFE_TO_EVICT) != safe.toString()) {
                    pods.setSafeToEvict(server.podName, safe)
                }
            }
    }

    /** False for a pod that fits no group and profile. */
    private fun adopt(pod: Pod): Boolean {
        val server = PodRecovery.serverFrom(pod, clock.instant())?.takeIf(::restorable) ?: return false
        if (lifecycle.restore(server)) {
            log.info("Restored server {} from pod {}", server.id, pod.metadata.name)
            repaired(RESTORED)
        }
        return true
    }

    private fun deleteOrphan(pod: Pod): Set<UUID> {
        log.warn("Deleting pod {}: it has ended, or fits no group and profile", pod.metadata.name)
        // With its grace: the agent of a STATIC server may still be saving its files (D-0320).
        pods.delete(pod.metadata.name)
        repaired(ORPHAN_DELETED)
        return setOfNotNull(PodObservation.serverId(pod))
    }

    private fun restorable(server: Server) =
        groups.find(server.groupId) != null && RuntimeProfile.find(server.profileId) != null

    private fun endWithoutPod(server: Server) {
        log.warn("Server {} has no pod; ending it", server.id)
        lifecycle.podEnded(server.id, PodEnd.STOPPED, "pod missing")
        repaired(MISSING_POD)
    }

    private fun dropStaleSessions(liveServers: Set<UUID>) {
        sessions.onlinePlayers().forEach { player ->
            val session = sessions.get(player) ?: return@forEach
            if (session.value.proxyId !in liveServers && sessions.remove(session)) repaired(STALE_SESSION)
        }
    }

    private fun failed(
        subject: String,
        error: Exception,
    ) {
        log.error("Reconciling {} failed; the next run tries again", subject, error)
        Counter.builder(FAILURES_METRIC).register(meters).increment()
    }

    private fun Server.expectsPod() = state != ServerState.REQUESTED && state != ServerState.STOPPED

    private fun repaired(kind: String) {
        Counter
            .builder(REPAIRS_METRIC)
            .tag("kind", kind)
            .register(meters)
            .increment()
    }

    private companion object {
        const val REPAIRS_METRIC = "ogcloud.controller.reconciler.repairs"
        const val FAILURES_METRIC = "ogcloud.controller.reconciler.failures"
        const val RESTORED = "restored"
        const val ORPHAN_DELETED = "orphan-deleted"
        const val MISSING_POD = "missing-pod"
        const val STALE_SESSION = "stale-session"
        const val STOP_REPEATED = "stop-repeated"
    }
}
