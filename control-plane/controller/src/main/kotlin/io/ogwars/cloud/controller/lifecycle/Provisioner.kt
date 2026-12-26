package io.ogwars.cloud.controller.lifecycle

import io.ogwars.cloud.controller.CONTROLLER
import io.ogwars.cloud.controller.config.LifecycleProperties
import io.ogwars.cloud.controller.kube.PodGateway
import io.ogwars.cloud.controller.kube.PodRefusedException
import io.ogwars.cloud.controller.kube.PodSpecBuilder
import io.ogwars.cloud.controller.leader.LeaderLoop
import io.ogwars.cloud.domain.crashloop.CrashLoopStatus
import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.network.NetworkSettings
import io.ogwars.cloud.domain.runtime.RuntimeProfile
import io.ogwars.cloud.domain.server.Server
import io.ogwars.cloud.domain.server.ServerState
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.NetworkSettingsStore
import io.ogwars.cloud.domain.store.ServerStateStore
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Creates pods for REQUESTED servers, oldest first, within the rate limit and PREPARING cap (D-0075), of which one group
 * holds at most half. A group whose pod Kubernetes refuses, say because the quota is used up, waits by itself.
 */
@Component
class Provisioner(
    private val servers: ServerStateStore,
    private val groups: GroupStore,
    private val network: NetworkSettingsStore,
    private val breaker: CrashLoopBreaker,
    private val builder: PodSpecBuilder,
    private val pods: PodGateway,
    private val lifecycle: LifecycleService,
    private val refusals: PodRefusals,
    private val properties: LifecycleProperties,
    private val clock: Clock,
) : LeaderLoop {
    private val log = LoggerFactory.getLogger(javaClass)
    private val waitingForEula = AtomicBoolean(false)

    override val name = "provisioner"
    override val interval: Duration get() = properties.provisioning.interval

    override fun runOnce() {
        val settings = network.load().value
        if (!eulaAccepted(settings)) return
        val all = servers.listAll().map { it.value }
        val limits = properties.provisioning
        val preparing =
            all
                .filter { it.state == ServerState.PREPARING && !fetchesItsWorld(it) }
                .groupingBy { it.groupId }
                .eachCount()
        val started = preparing.toMutableMap()
        var budget = minOf(limits.podsPerRun, limits.maxPreparing - preparing.values.sum())
        val groupCache = mutableMapOf<GroupId, Group?>()
        val refused = mutableSetOf<GroupId>()
        for (server in all.filter { it.state == ServerState.REQUESTED }.sortedWith(OLDEST_FIRST)) {
            if (budget <= 0) return
            // One refusal a run tells enough: the group's other servers must not use up what the others wait for.
            if (server.groupId in refused) continue
            if (started.getOrDefault(server.groupId, 0) >= limits.maxPreparingPerGroup) continue
            val group = groupCache.getOrPut(server.groupId) { groups.find(server.groupId)?.value }
            if (!startable(server, group) || group == null || waitsForVolume(server)) continue
            try {
                provision(server, group, settings)
                refusals.taken(group.id)
                started.merge(group.id, 1, Int::plus)
                budget--
            } catch (e: PodRefusedException) {
                refused += group.id
                if (e.forGood) {
                    cannotBuild(server, e)
                    continue
                }
                if (refusals.refused(group.id, e.message.orEmpty())) {
                    log.warn("Kubernetes refuses servers of group {}; trying again: {}", group.id, e.message)
                }
            }
        }
    }

    /**
     * After this long the deadline sweeper leaves only STATIC servers whose loader is at work, for hours with a large
     * world (D-0323). The limits are for what starts, so after a restore those must not keep every other group waiting.
     */
    private fun fetchesItsWorld(server: Server): Boolean =
        server.groupType == GroupType.STATIC &&
            Duration.between(server.stateSince, clock.instant()) > properties.timeouts.preparing

    private fun eulaAccepted(settings: NetworkSettings): Boolean {
        if (settings.eulaAccepted) {
            waitingForEula.set(false)
            return true
        }
        if (!waitingForEula.getAndSet(
                true,
            )
        ) {
            log.warn("Servers wait until a network owner accepts the Minecraft EULA (D-0046)")
        }
        return false
    }

    private fun startable(
        server: Server,
        group: Group?,
    ): Boolean {
        if (group == null) {
            lifecycle.stopNow(server.id, CONTROLLER, "group ${server.groupId} no longer exists")
            return false
        }
        // Backing-off and paused groups keep their requests; the deadline sweeper ends ones that wait too long.
        return breaker.status(group.id) == CrashLoopStatus.Healthy
    }

    private fun waitsForVolume(server: Server): Boolean {
        val holder = pods.volumeHolder(server) ?: return false
        if (refusals.refused(server.groupId, "pod ${holder.metadata.name} still uses its volume")) {
            log.info("Server {} waits until pod {} has left its volume", server.id, holder.metadata.name)
        }
        return true
    }

    private fun provision(
        server: Server,
        group: Group,
        settings: NetworkSettings,
    ) {
        try {
            val profile =
                RuntimeProfile.find(server.profileId)
                    ?: throw IllegalArgumentException("Unknown runtime profile ${server.profileId}")
            if (group.type == GroupType.STATIC) pods.ensureVolumeClaim(builder.staticVolumeClaim(group))
            val pod = builder.pod(server, group, profile, settings.defaultGroupId)
            pods.create(pod)
            // A stop that landed between reading the request and creating the pod already ran; remove the pod it missed.
            if (lifecycle.podCreated(server.id) == null && stopped(server)) {
                pods.delete(pod.metadata.name)
            }
        } catch (e: IllegalArgumentException) {
            cannotBuild(server, e)
        }
    }

    /** Its group's configuration makes no pod, now or later. That counts as a crash, or it would go on for ever. */
    private fun cannotBuild(
        server: Server,
        cause: RuntimeException,
    ) = lifecycle.podEnded(server.id, PodEnd.FAILED, "cannot be built: ${cause.message}")

    private fun stopped(server: Server): Boolean {
        val state = servers.get(server.id)?.value?.state
        return state == null || state == ServerState.STOPPING || state == ServerState.STOPPED
    }

    private companion object {
        val OLDEST_FIRST = compareBy<Server>({ it.stateSince }, { it.id })
    }
}
