package io.ogwars.cloud.controller.lifecycle

import io.ogwars.cloud.controller.config.LifecycleProperties
import io.ogwars.cloud.controller.jobs.RollingGroups
import io.ogwars.cloud.controller.kube.ObservedPods
import io.ogwars.cloud.controller.kube.PodObservation
import io.ogwars.cloud.controller.leader.LeaderLoop
import io.ogwars.cloud.controller.leader.forEachGuarded
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.common.IdGenerator
import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.scaling.Autoscaler
import io.ogwars.cloud.domain.scaling.GroupSnapshot
import io.ogwars.cloud.domain.scaling.ScalingAction
import io.ogwars.cloud.domain.scaling.ScalingDecision
import io.ogwars.cloud.domain.scaling.ScalingLogEntry
import io.ogwars.cloud.domain.server.Server
import io.ogwars.cloud.domain.store.CrashFailureStore
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.NetworkSettingsStore
import io.ogwars.cloud.domain.store.ScalingCooldownStore
import io.ogwars.cloud.domain.store.ScalingLogStore
import io.ogwars.cloud.domain.store.ServerStateStore
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Applies the domain [Autoscaler] to every group. The cooldown lives in Valkey, so a new leader keeps it. Drain
 * timeouts are the deadline sweeper's job, so they still run while maintenance pauses scaling.
 */
@Component
class AutoscalerLoop(
    private val servers: ServerStateStore,
    private val groups: GroupStore,
    private val network: NetworkSettingsStore,
    private val cooldowns: ScalingCooldownStore,
    private val failures: CrashFailureStore,
    private val rolling: RollingGroups,
    private val pods: ObservedPods,
    private val autoscaler: Autoscaler,
    private val lifecycle: LifecycleService,
    private val scalingLog: ScalingLogStore,
    private val events: ServerEvents,
    private val ids: IdGenerator,
    private val properties: LifecycleProperties,
    private val clock: Clock,
    private val meters: MeterRegistry,
) : LeaderLoop {
    private val log = LoggerFactory.getLogger(javaClass)

    override val name = "autoscaler"
    override val interval: Duration get() = properties.scaleInterval

    override fun runOnce() {
        val maintenance = network.load().value.maintenance
        val current = servers.listAll().map { it.value }
        val unrecorded = groupsWithUnrecordedServers(current.mapTo(HashSet()) { it.id })
        val byGroup = current.groupBy { it.groupId }
        val rolled = rolling.current()
        val now = clock.instant()
        groups.findAll().map { it.value }.forEachGuarded(::scalingFailed) { group ->
            if (group.id in unrecorded) {
                log.info("Group {} has servers whose records are lost; scaling waits for the reconciler", group.id)
                return@forEachGuarded
            }
            scale(group, byGroup[group.id].orEmpty(), maintenance, group.id in rolled, now)
        }
    }

    /** Groups whose records do not tell what runs, as after Valkey lost them: scaling them would start everything twice. */
    private fun groupsWithUnrecordedServers(recorded: Set<UUID>): Set<GroupId> =
        pods
            .current()
            .filter { it.metadata.deletionTimestamp == null && PodObservation.of(it) !is PodObservation.Ended }
            .filter { PodObservation.serverId(it) !in recorded }
            .mapNotNullTo(HashSet(), PodObservation::groupId)

    private fun scalingFailed(
        group: Group,
        error: Exception,
    ) {
        log.error("Scaling group {} failed", group.id, error)
        Counter
            .builder(FAILURES_METRIC)
            .tag("group", group.id.value)
            .register(meters)
            .increment()
    }

    private fun scale(
        group: Group,
        members: List<Server>,
        maintenance: Boolean,
        rolling: Boolean,
        now: Instant,
    ) {
        val snapshot =
            GroupSnapshot(
                group,
                members,
                cooldowns.lastScaledAt(group.id),
                maintenance,
                failures.isPaused(group.id),
                rolling,
            )
        val decisions = autoscaler.decide(snapshot, now)
        if (decisions.isEmpty()) return
        decisions.forEach { apply(group, it, now) }
        if (decisions.size < Autoscaler.MAX_AT_ONCE) cooldowns.record(group.id, now, group.scaling.cooldown)
    }

    private fun apply(
        group: Group,
        decision: ScalingDecision,
        now: Instant,
    ) {
        val reason = "autoscaler: ${decision.reason.name.lowercase()}"
        val (action, serverId) =
            when (decision) {
                is ScalingDecision.Start -> {
                    // A STATIC group whose server another caller just requested needs nothing more.
                    ScalingAction.START to (start(group) ?: return)
                }

                is ScalingDecision.Drain -> {
                    lifecycle.drain(decision.serverId, ACTOR, reason, scaledDown = true)
                    ScalingAction.DRAIN to decision.serverId
                }

                is ScalingDecision.Undrain -> {
                    lifecycle.undrain(decision.serverId, ACTOR, reason)
                    ScalingAction.UNDRAIN to decision.serverId
                }
            }
        val entry = ScalingLogEntry(ids.next(), now, group.id, action, serverId, decision.reason)
        scalingLog.append(entry)
        events.scalingDecided(entry)
        Counter
            .builder(DECISIONS_METRIC)
            .tag("group", group.id.value)
            .tag("action", action.name.lowercase())
            .register(meters)
            .increment()
    }

    private fun start(group: Group): UUID? =
        lifecycle.request(ids.next(), group.id, group.type, group.profileId, ACTOR)?.id

    private companion object {
        val ACTOR = Actor.system("autoscaler")
        const val DECISIONS_METRIC = "ogcloud.controller.scaling.decisions"
        const val FAILURES_METRIC = "ogcloud.controller.scaling.failures"
    }
}
