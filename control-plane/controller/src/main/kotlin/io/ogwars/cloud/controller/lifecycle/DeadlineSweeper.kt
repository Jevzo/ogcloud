package io.ogwars.cloud.controller.lifecycle

import io.ogwars.cloud.controller.CONTROLLER
import io.ogwars.cloud.controller.config.LifecycleProperties
import io.ogwars.cloud.controller.kube.PodGateway
import io.ogwars.cloud.controller.kube.PodObservation
import io.ogwars.cloud.controller.leader.LeaderLoop
import io.ogwars.cloud.controller.leader.LeaderService
import io.ogwars.cloud.controller.leader.forEachGuarded
import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.problem.PlatformProblem
import io.ogwars.cloud.domain.server.LifecyclePolicy
import io.ogwars.cloud.domain.server.OverdueAction
import io.ogwars.cloud.domain.server.Server
import io.ogwars.cloud.domain.server.ServerState
import io.ogwars.cloud.domain.server.TransferTarget
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.NetworkSettingsStore
import io.ogwars.cloud.domain.store.ProblemStore
import io.ogwars.cloud.domain.store.ServerStateStore
import io.fabric8.kubernetes.api.model.Pod
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Every state has a deadline: stuck servers are cleaned up, silent ones stopped, drained ones moved on. */
@Component
class DeadlineSweeper(
    private val servers: ServerStateStore,
    private val groups: GroupStore,
    private val network: NetworkSettingsStore,
    private val policy: LifecyclePolicy,
    private val lifecycle: LifecycleService,
    private val pods: PodGateway,
    private val refusals: PodRefusals,
    private val events: ServerEvents,
    private val problems: ProblemStore,
    private val properties: LifecycleProperties,
    private val clock: Clock,
    private val meters: MeterRegistry,
) : LeaderLoop,
    LeaderService {
    private val log = LoggerFactory.getLogger(javaClass)

    private val stallLimit = properties.timeouts.heartbeat.dividedBy(STALLS_PER_TIMEOUT)

    /** Servers whose players were already sent away, so the transfer is requested once per drain. */
    private val transferred: MutableSet<UUID> = ConcurrentHashMap.newKeySet()

    /**
     * Since when requested STATIC servers wait for nothing but their turn: when their volume was last seen in use, or when
     * this leader first saw them.
     */
    private val volumeFreeSince = ConcurrentHashMap<UUID, Instant>()

    /** Since when heartbeats arrive, as far as this leader has seen; null while they do not. */
    private var heartbeatsSince: Instant? = null

    /** When a sweep last read the servers. Without sweeps, as while Valkey is away, nobody watches the heartbeats. */
    private var watchedAt: Instant? = null

    override val name = "deadline-sweeper"
    override val interval: Duration get() = properties.sweepInterval

    // What an earlier leadership saw is out of date by now, so every server gets its full time again.
    override fun startLeading() {
        watchedAt = null
        volumeFreeSince.clear()
    }

    override fun stopLeading() = Unit

    override fun runOnce() {
        val defaultGroupId = network.load().value.defaultGroupId
        val now = clock.instant()
        val current = servers.listAll().map { it.value }
        val known = current.mapTo(HashSet()) { it.id }
        transferred.retainAll(known)
        volumeFreeSince.keys.retainAll(known)
        if (watchedAt?.let { Duration.between(it, now) > stallLimit } != false) heartbeatsSince = null
        watchedAt = now
        heartbeatsSince = if (heartbeatsFlowing(current, now)) heartbeatsSince ?: now else null
        val groupCache = mutableMapOf<GroupId, Group?>()
        val overstayed = mutableListOf<Pair<Server, TransferTarget>>()
        current.forEachGuarded(::sweepFailed) { server ->
            if (server.state == ServerState.STOPPED) {
                lifecycle.podEnded(server.id, PodEnd.STOPPED, "its end was interrupted")
                return@forEachGuarded
            }
            val group = groupCache.getOrPut(server.groupId) { groups.find(server.groupId)?.value }
            if (group == null) {
                withoutGroup(server, now)
                return@forEachGuarded
            }
            if (server.state == ServerState.REQUESTED && server.groupType == GroupType.STATIC) watchVolume(server, now)
            when (val action = policy.overdueAction(server, group, defaultGroupId, now, heartbeatsSince)) {
                is OverdueAction.CleanUp -> {
                    cleanUp(server, action.reason)
                }

                is OverdueAction.Stop -> {
                    // A server that hangs would use up all its time and keep its group's next one waiting. What it could not
                    // save stays on its volume (D-0320).
                    val grace = properties.timeouts.stopping.takeIf { action.isSilent && server.savesOnStop }
                    lifecycle.stopNow(server.id, CONTROLLER, action.reason, grace)
                }

                is OverdueAction.TransferPlayers -> {
                    overstayed += server to action.target
                }

                OverdueAction.None -> {}
            }
        }
        // Last, and ended by the first failure: with Kafka away each one waits until its publish gives up.
        overstayed.forEach { (server, target) -> transferOnce(server, target) }
    }

    private val Server.savesOnStop get() = groupType == GroupType.STATIC

    /**
     * When none of several servers that ran before heartbeated for a while, the heartbeat pipeline (Kafka, the consumers)
     * is stalled rather than every server dead, and stopping them all would take the network down. The same goes for a
     * good part of them. A single silent server is stopped: crashed pods are caught by the pod watcher anyway.
     */
    private fun heartbeatsFlowing(
        current: List<Server>,
        now: Instant,
    ): Boolean {
        val reporting = current.filter { it.state in REPORTING_STATES || it.isRestored }
        if (reporting.size < MIN_FLEET_FOR_STALL_CHECK) return true
        val silent = reporting.filterNot { isWithin(stallLimit, it.lastHeartbeatAt) }
        val flowing = silent.size < reporting.size && !wentSilentTogether(silent, reporting)
        if (!flowing) {
            log.warn(
                "{} of {} running servers did not heartbeat within {}; holding back heartbeat stops",
                silent.size,
                reporting.size,
                stallLimit,
            )
            Counter.builder(STALLED_METRIC).register(meters).increment()
            problems.report(PlatformProblem.HEARTBEATS_STALLED, "", now, STALL_SHOWN)
        }
        return flowing
    }

    /**
     * One of Kafka's partitions, of the controllers that read them or of the gateways may stall alone, which silences some
     * servers of any group while they go on answering on their port. Servers of one group alone may well hang together,
     * and those of a dead node do not answer.
     */
    private fun wentSilentTogether(
        silent: List<Server>,
        reporting: List<Server>,
    ): Boolean {
        fun isMany(servers: List<Server>) =
            servers.size >= MIN_SILENT_TOGETHER &&
                servers.size * SILENT_SHARE > reporting.size &&
                servers.distinctBy { it.groupId }.size > 1
        if (!isMany(silent)) return false
        val answering =
            pods
                .list()
                .filter(
                    PodObservation::isReady,
                ).mapNotNullTo(mutableSetOf(), PodObservation::serverId)
        return isMany(silent.filter { it.id in answering })
    }

    private fun sweepFailed(
        server: Server,
        error: Exception,
    ) {
        log.error("Sweeping server {} failed; the next sweep tries again", server.id, error)
        Counter.builder(FAILURES_METRIC).register(meters).increment()
    }

    /** A deleted group's servers stop; one whose pod will not go is forced away after the STOPPING deadline. */
    private fun withoutGroup(
        server: Server,
        now: Instant,
    ) {
        when {
            server.state != ServerState.STOPPING -> {
                lifecycle.stopNow(
                    server.id,
                    CONTROLLER,
                    "group ${server.groupId} no longer exists",
                )
            }

            Duration.between(
                server.stateSince,
                now,
            ) > properties.timeouts.stopping -> {
                cleanUp(server, "pod did not terminate")
            }
        }
    }

    // Marked only after the publish succeeded, so a failed one is retried next sweep.
    private fun transferOnce(
        server: Server,
        target: TransferTarget,
    ) {
        if (server.id in transferred) return
        events.transferPlayers(server.id, target)
        transferred.add(server.id)
    }

    /**
     * A server that never became healthy, or whose pod will not terminate, is forgotten. Only the latter's pod is forced
     * away: Kubernetes would forget the former's while its containers still use a STATIC group's volume. Only a server
     * that hung while starting failed by itself: before, it waits for a node, images and its files (D-0324).
     */
    private fun cleanUp(
        server: Server,
        reason: String,
    ) {
        if (takesItsTime(server)) return
        val stopping = server.state == ServerState.STOPPING
        val cause =
            when (server.state) {
                ServerState.REQUESTED -> refusals.of(server.groupId)
                ServerState.PREPARING -> podOf(server)?.let(PodObservation::waitingFor)
                else -> null
            }
        pods.delete(server.podName, if (stopping) Duration.ZERO else null)
        val end = if (server.state == ServerState.STARTING) PodEnd.FAILED else PodEnd.STOPPED
        lifecycle.podEnded(server.id, end, cause?.let { "$reason: $it" } ?: reason)
    }

    private fun podOf(server: Server): Pod? = pods.listOf(server.groupId).find { it.metadata.name == server.podName }

    private fun watchVolume(
        server: Server,
        now: Instant,
    ) {
        if (server.id !in volumeFreeSince.keys || pods.volumeHolder(server) != null) volumeFreeSince[server.id] = now
    }

    /**
     * What large worlds make last longer than any deadline, and what ends by itself (D-0323). Once it has, the server still
     * gets the usual time for what comes next.
     */
    private fun takesItsTime(server: Server): Boolean =
        when (server.state) {
            ServerState.STOPPING -> stillStopping(server)
            ServerState.REQUESTED -> isWithin(properties.timeouts.requested, volumeFreeSince[server.id])
            ServerState.PREPARING -> server.groupType == GroupType.STATIC && podOf(server)?.let(::loads) == true
            else -> false
        }

    private fun loads(pod: Pod) =
        PodObservation.isLoading(pod) || isWithin(properties.timeouts.preparing, PodObservation.loadedAt(pod))

    private fun isWithin(
        time: Duration,
        since: Instant?,
    ) = since != null && Duration.between(since, clock.instant()) <= time

    /**
     * Force would cut off the push of a STATIC server (D-0320), so a pod keeps the grace Kubernetes gave it, and one
     * whose delete never arrived gets it now.
     */
    private fun stillStopping(server: Server): Boolean {
        val pod = podOf(server) ?: return false
        val until = pod.metadata.deletionTimestamp?.let(Instant::parse)
        if (until == null) pods.delete(server.podName)
        return until == null || until.isAfter(clock.instant())
    }

    private companion object {
        val REPORTING_STATES = setOf(ServerState.RUNNING, ServerState.DRAINING)
        const val STALLED_METRIC = "ogcloud.controller.heartbeats.stalled"
        const val FAILURES_METRIC = "ogcloud.controller.sweep.failures"
        const val MIN_FLEET_FOR_STALL_CHECK = 2

        /** Fewer silent servers than this, or no more than one in [SILENT_SHARE], are the servers' own trouble. */
        const val MIN_SILENT_TOGETHER = 3
        const val SILENT_SHARE = 4

        /** A stall shows long before the timeout, so a server heard last just before it is never taken for dead. */
        const val STALLS_PER_TIMEOUT = 3L

        /** Several sweeps long, so the dashboard's note does not come and go. */
        val STALL_SHOWN: Duration = Duration.ofMinutes(1)
    }
}
