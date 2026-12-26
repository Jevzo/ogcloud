package io.ogwars.cloud.domain.scaling

import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.server.GameState
import io.ogwars.cloud.domain.server.Server
import io.ogwars.cloud.domain.server.ServerState
import java.time.Duration
import java.time.Instant
import java.util.UUID

enum class ScalingReason {
    MIN_ONLINE,
    LOAD,
    SCALE_DOWN,
    STATIC,
}

sealed interface ScalingDecision {
    val reason: ScalingReason

    data class Start(
        override val reason: ScalingReason,
    ) : ScalingDecision

    /** The lifecycle policy decides whether a drain becomes an immediate stop. */
    data class Drain(
        val serverId: UUID,
        override val reason: ScalingReason,
    ) : ScalingDecision

    data class Undrain(
        val serverId: UUID,
        override val reason: ScalingReason,
    ) : ScalingDecision
}

/** Everything the autoscaler needs about one group at one moment. */
data class GroupSnapshot(
    val group: Group,
    val servers: List<Server>,
    /** When the last non-empty decision was applied; drives the cooldown. */
    val lastScaledAt: Instant?,
    val networkMaintenance: Boolean,
    /** Set by the crash-loop breaker; a paused group gets no new servers. */
    val paused: Boolean,
    /** A job is replacing the group's servers, starting each replacement before it stops the old one (D-0242). */
    val rolling: Boolean,
)

/** Pure scaling rules: a snapshot in, decisions out. The controller applies them and records the time. */
class Autoscaler {
    fun decide(
        snapshot: GroupSnapshot,
        now: Instant,
    ): List<ScalingDecision> {
        val group = snapshot.group
        if (snapshot.networkMaintenance || group.maintenance || snapshot.paused) return emptyList()
        val decisions =
            when (group.type) {
                GroupType.STATIC -> {
                    decideStatic(group, snapshot.servers)
                }

                GroupType.PROXY -> {
                    if (onCooldown(
                            snapshot,
                            now,
                        )
                    ) {
                        emptyList()
                    } else {
                        decideProxies(group, snapshot.servers, snapshot.rolling)
                    }
                }

                GroupType.DYNAMIC -> {
                    if (onCooldown(
                            snapshot,
                            now,
                        )
                    ) {
                        emptyList()
                    } else {
                        decideDynamic(group, snapshot.servers)
                    }
                }
            }
        // During a roll the surplus is the replacement, the youngest and emptiest server; the roll stops the old one.
        return (if (snapshot.rolling) decisions.filterNot { it is ScalingDecision.Drain } else decisions).take(
            MAX_AT_ONCE,
        )
    }

    private fun onCooldown(
        snapshot: GroupSnapshot,
        now: Instant,
    ): Boolean {
        val last = snapshot.lastScaledAt ?: return false
        return Duration.between(last, now) < snapshot.group.scaling.cooldown
    }

    private fun decideStatic(
        group: Group,
        servers: List<Server>,
    ): List<ScalingDecision> {
        val wanted = group.scaling.minOnline >= 1
        val active = servers.any { it.state != ServerState.STOPPED }
        return if (wanted && !active) listOf(ScalingDecision.Start(ScalingReason.STATIC)) else emptyList()
    }

    private fun decideProxies(
        group: Group,
        servers: List<Server>,
        rolling: Boolean,
    ): List<ScalingDecision> {
        val scaling = group.scaling
        val running = servers.filter { it.state == ServerState.RUNNING }
        // Only the autoscaler's own scale-downs come back; the others leave for good and take no slot (D-0300, D-0324).
        val draining = if (rolling) emptyList() else servers.filter { it.scaledDown }
        val pending = servers.count { it.state.isPending }
        val totalActive = running.size + pending + draining.size

        val available = running.size + pending
        if (available < scaling.minOnline) {
            // Bringing a draining proxy back is cheaper than starting a new one.
            val deficit = scaling.minOnline - available
            val undrained = draining.take(deficit).map { ScalingDecision.Undrain(it.id, ScalingReason.MIN_ONLINE) }
            val remaining = deficit - undrained.size
            val started =
                if (remaining > 0 && totalActive + remaining <= scaling.maxInstances) {
                    List(remaining) { ScalingDecision.Start(ScalingReason.MIN_ONLINE) }
                } else {
                    emptyList()
                }
            return undrained + started
        }

        if (needsMore(running, pending, group)) {
            val candidate = draining.firstOrNull()
            return when {
                candidate != null -> listOf(ScalingDecision.Undrain(candidate.id, ScalingReason.LOAD))
                totalActive < scaling.maxInstances -> listOf(ScalingDecision.Start(ScalingReason.LOAD))
                else -> emptyList()
            }
        }
        if (surplus(running, group) == 0) return emptyList()
        return listOf(ScalingDecision.Drain(running.minBy { it.players }.id, ScalingReason.SCALE_DOWN))
    }

    private fun decideDynamic(
        group: Group,
        servers: List<Server>,
    ): List<ScalingDecision> {
        val scaling = group.scaling
        // Only lobbies count as capacity, so servers in a running game are never drained.
        val lobbies = servers.filter { it.state == ServerState.RUNNING && it.gameState == GameState.LOBBY }
        val pending = servers.count { it.state.isPending }
        val totalActive = servers.count { it.state != ServerState.STOPPED }

        val available = lobbies.size + pending
        if (available < scaling.minOnline && totalActive < scaling.maxInstances) {
            val toStart = minOf(scaling.minOnline - available, scaling.maxInstances - totalActive)
            return List(toStart) { ScalingDecision.Start(ScalingReason.MIN_ONLINE) }
        }

        if (needsMore(lobbies, pending, group)) {
            return if (totalActive < scaling.maxInstances) {
                listOf(ScalingDecision.Start(ScalingReason.LOAD))
            } else {
                emptyList()
            }
        }
        // The youngest empty lobbies go first.
        return lobbies
            .filter { it.players == 0 }
            .sortedByDescending { it.startedAt }
            .take(surplus(lobbies, group))
            .map { ScalingDecision.Drain(it.id, ScalingReason.SCALE_DOWN) }
    }

    /** Servers on their way count as room, or a slow start would bring another one with every cooldown. */
    private fun needsMore(
        running: List<Server>,
        pending: Int,
        group: Group,
    ): Boolean = load(running, running.size + pending, group) > group.scaling.scaleUpThreshold

    /**
     * How many of [running] the group can do without. The others' load stays below the middle of both thresholds, so
     * that no new server starts right after (D-0324).
     */
    private fun surplus(
        running: List<Server>,
        group: Group,
    ): Int {
        val scaling = group.scaling
        if (load(running, running.size, group) >= scaling.scaleDownThreshold) return 0
        val middle = (scaling.scaleDownThreshold + scaling.scaleUpThreshold) / 2
        val most = maxOf(running.size - scaling.minOnline, 0)
        return (most downTo 1).firstOrNull { load(running, running.size - it, group) <= middle } ?: 0
    }

    /** The players of [running] per slot if [servers] took them; without servers there is nothing to measure. */
    private fun load(
        running: List<Server>,
        servers: Int,
        group: Group,
    ): Double {
        val players = running.sumOf { it.players }
        if (servers == 0) return if (players == 0) 0.0 else Double.POSITIVE_INFINITY
        return players.toDouble() / (servers * group.scaling.playersPerServer)
    }

    companion object {
        /**
         * A group that asks for hundreds of servers gets them over several rounds, not in one burst; a full round starts
         * no cooldown, so the next one goes on.
         */
        const val MAX_AT_ONCE = 50
    }
}
