package io.ogwars.cloud.controller.jobs

import io.ogwars.cloud.controller.config.LifecycleProperties
import io.ogwars.cloud.controller.config.PodProperties
import io.ogwars.cloud.controller.kube.PodGateway
import io.ogwars.cloud.controller.kube.PodObservation
import io.ogwars.cloud.controller.lifecycle.LifecycleService
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.common.IdGenerator
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.server.Server
import io.ogwars.cloud.domain.server.ServerState
import io.ogwars.cloud.domain.store.CrashFailureStore
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.ServerStateStore
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

sealed interface RollResult {
    data class Running(
        val state: Map<String, String>,
        val completedPhases: Int,
        val message: String,
    ) : RollResult

    data object Finished : RollResult

    data class Failed(
        val reason: String,
    ) : RollResult
}

/** How a roll treats the servers it replaces. */
data class RollOptions(
    val actor: Actor,
    val batchSize: Int,
    /** Graceful rolls drain and wait for players to leave; restarts during maintenance stop servers right away. */
    val graceful: Boolean,
    /** Leaves a group whose servers cannot be replaced as it is and goes on with the others (D-0300). */
    val passBrokenGroups: Boolean = false,
) {
    init {
        require(batchSize > 0) { "batchSize must be positive" }
    }
}

/**
 * Replaces the servers of groups phase by phase and batch by batch. Replacements start before the old servers stop,
 * except for STATIC groups with their single volume. All state is in the returned map and every stage can be repeated,
 * so a new leader resumes the roll. One that passes broken groups fails only once every other group is through.
 */
@Component
class RollingRestart(
    private val servers: ServerStateStore,
    private val groups: GroupStore,
    private val failures: CrashFailureStore,
    private val lifecycle: LifecycleService,
    private val ids: IdGenerator,
    private val properties: LifecycleProperties,
    private val pods: PodGateway,
    private val podSettings: PodProperties,
    private val clock: Clock,
) {
    fun step(
        phases: List<List<GroupId>>,
        state: Map<String, String>,
        options: RollOptions,
    ): RollResult {
        val phase = state[PHASE]?.toInt() ?: 0
        if (phase >= phases.size) return finished(brokenGroups(state))
        val groupIds = phases[phase]
        val roll = Roll(state, phase, stagesFor(groupIds), options)
        return when (val stage = state[STAGE] ?: START) {
            START -> roll.startPhase(groupIds)
            PLAN -> roll.plan()
            REPLACE -> roll.replace()
            WAIT_NEW -> roll.waitForReplacements()
            STOP -> roll.stopOld()
            WAIT_OLD -> roll.waitForOldGone()
            else -> RollResult.Failed("Unknown roll stage $stage")
        }
    }

    /** The groups a roll in [state] gave up on; it leaves their servers alone. */
    fun brokenGroups(state: Map<String, String>): Set<GroupId> = state.list(BROKEN).mapTo(mutableSetOf(), ::GroupId)

    private fun finished(broken: Set<GroupId>): RollResult =
        if (broken.isEmpty()) {
            RollResult.Finished
        } else {
            RollResult.Failed("Servers of ${broken.joinToString()} could not be replaced; every other group's were")
        }

    private fun stagesFor(groupIds: List<GroupId>) =
        if (groupIds.any { groups.find(it)?.value?.type == GroupType.STATIC }) STOP_FIRST else REPLACE_FIRST

    /** One step of one phase; [stages] is the order of the stages each batch goes through. */
    private inner class Roll(
        private val state: Map<String, String>,
        private val phase: Int,
        private val stages: List<String>,
        private val options: RollOptions,
    ) {
        private val label = "phase ${phase + 1}"

        fun startPhase(groupIds: List<GroupId>): RollResult {
            // The pods first: a server that starts meanwhile has its record by the time the records are read.
            val running = groupIds.flatMap { group -> withPods(group).map { entry(group.value, it) } }
            val recorded = groupIds.flatMap(servers::listByGroup).map { it.value }
            val unrecorded = running - recorded.map { entry(it.groupId.value, it.id) }.toSet()
            val current = recorded.filter { it.state != ServerState.STOPPING }
            val (leaving, staying) = current.partition { options.graceful && it.state == ServerState.DRAINING }
            // They need no replacement; stopping them again keeps the autoscaler from bringing them back afterwards.
            stopEach(leaving.map { it.id })
            val queue = staying.map { entry(it.groupId.value, it.id) } + unrecorded
            return nextBatch(state + (QUEUE to queue.joinedList()))
        }

        /** The replacement ids are saved before any is requested, so a repeated step requests the same servers. */
        fun plan(): RollResult {
            val planned = state.list(BATCH).map { entry(groupOf(it), ids.next()) }
            return running(
                state + mapOf(NEW to planned.joinedList(), STAGE to REPLACE),
                "$label: replacing ${counted(planned.size, "server")}",
            )
        }

        fun replace(): RollResult {
            val requested =
                state.list(NEW).mapNotNull { planned ->
                    val group = groups.find(GroupId(groupOf(planned)))?.value ?: return@mapNotNull null
                    val server = lifecycle.request(idOf(planned), group.id, group.type, group.profileId, options.actor)
                    // A STATIC group's only server may have been started meanwhile (autoscaler, admin): it is the replacement.
                    val id =
                        server?.id ?: occupant(group.id)
                            ?: return RollResult.Running(
                                state,
                                phase,
                                "$label: waiting for ${group.id} to free its volume",
                            )
                    entry(group.id.value, id)
                }
            return advance(
                state + (NEW to requested.joinedList()),
                REPLACE,
                "$label: waiting for ${counted(requested.size, "replacement")}",
            )
        }

        fun waitForReplacements(): RollResult {
            val pending = state.list(NEW)
            val paused = pending.filter { failures.isPaused(GroupId(groupOf(it))) }
            if (paused.isNotEmpty()) return giveUp(paused, "did not start: they keep failing, so the group is paused")
            val records = pending.associateWith { servers.get(idOf(it))?.value }
            val gone = pending.filter { records[it] == null }.let { it - unrecorded(it).toSet() }
            if (gone.isNotEmpty()) return giveUp(gone, "did not start: they ended before they ran")
            val starting = pending.filterNot { records[it]?.let(::hasRun) == true }
            // What ran once did start, however soon it ends again.
            val left = state + (NEW to starting.joinedList())
            if (starting.isEmpty()) return advance(left, WAIT_NEW, "$label: replacements running")
            val message = "$label: waiting for ${counted(starting.size, "replacement")}"
            if (starting.any { records[it]?.let(::mayLoad) == true }) {
                return running(left + (SINCE to clock.millis().toString()), message)
            }
            val limit = properties.timeouts.untilRunning + savingTime(starting)
            if (waited() > limit) return giveUp(starting, "did not start within ${limit.inWords()}")
            return running(left, message)
        }

        fun stopOld(): RollResult {
            stopEach(state.list(BATCH).map(::idOf))
            return advance(state, STOP, "$label: stopping old servers")
        }

        fun waitForOldGone(): RollResult {
            val batch = state.list(BATCH)
            val records = batch.associateWith { servers.get(idOf(it))?.value }
            val unrecorded = unrecorded(batch.filter { records[it] == null })
            val remaining = batch.filter { old -> records[old]?.let { !isLeft(it) } ?: (old in unrecorded) }
            if (remaining.isEmpty()) return advance(state, WAIT_OLD, "$label: old servers replaced")
            // A Valkey failover may have lost the stop.
            stopEach(remaining.filter { records[it]?.state == ServerState.RUNNING }.map(::idOf))
            val limit = if (options.graceful) drainingTime(batch) else STOP_TIMEOUT + savingTime(batch)
            if (waited() > limit) return giveUp(remaining, "did not stop within ${limit.inWords()}")
            return running(state, "$label: waiting for ${counted(remaining.size, "old server")} to stop")
        }

        /** An old STATIC server saves its world before it is gone, and its successor waits for the volume until then. */
        private fun savingTime(entries: List<String>): Duration =
            if (entries.any { groups.find(GroupId(groupOf(it)))?.value?.type == GroupType.STATIC }) {
                podSettings.staticTerminationGracePeriod
            } else {
                Duration.ZERO
            }

        /** As long as the slowest of the groups gives its players to leave, and then the time its server stops in. */
        private fun drainingTime(entries: List<String>): Duration {
            val timeouts = properties.timeouts
            val drained = entries.maxOf { groups.find(GroupId(groupOf(it)))?.value?.drainTimeout ?: Duration.ZERO }
            val limit = drained + timeouts.transferGrace + timeouts.stopping + savingTime(entries)
            return maxOf(limit, GRACEFUL_STOP_TIMEOUT)
        }

        /** Those whose record was lost while their pod runs on. The reconciler brings it back, so that they can be stopped. */
        private fun unrecorded(entries: List<String>): List<String> =
            entries.groupBy(::groupOf).flatMap { (group, ofGroup) ->
                val running = withPods(GroupId(group))
                ofGroup.filter { idOf(it) in running }
            }

        /** The servers of [groupId] whose pods run and are to go on, recorded or not. */
        private fun withPods(groupId: GroupId): List<UUID> =
            pods
                .unrecorded(groupId, emptySet())
                .filter { it.metadata.deletionTimestamp == null }
                .mapNotNull(PodObservation::serverId)

        /** Fetching a large world may take hours, and the deadline sweeper ends a server that does not (D-0323). */
        private fun mayLoad(server: Server) =
            server.state == ServerState.PREPARING && server.groupType == GroupType.STATIC

        private fun hasRun(server: Server) = server.state == ServerState.RUNNING || server.lastHeartbeatAt != null

        /** A proxy that takes no new players is done with, however long its last ones stay on it (D-0322). */
        private fun isLeft(server: Server) =
            options.graceful && server.groupType == GroupType.PROXY && server.state != ServerState.RUNNING

        /** The groups of [entries] cannot be replaced: the roll fails, or drops all they have left and goes on. */
        private fun giveUp(
            entries: List<String>,
            reason: String,
        ): RollResult {
            val broken = entries.map(::groupOf).toSet()
            val problem = "servers of ${broken.joinToString()} $reason"
            if (!options.passBrokenGroups) return RollResult.Failed("$label: $problem")
            val left = listOf(QUEUE, BATCH, NEW).associateWith { key -> withoutGroups(state.list(key), broken) }
            return running(
                state + left + (BROKEN to (state.list(BROKEN) + broken).joinedList()),
                "$label: $problem, going on without them",
            )
        }

        private fun withoutGroups(
            entries: List<String>,
            groupIds: Set<String>,
        ) = entries.filter { groupOf(it) !in groupIds }.joinedList()

        private fun stopEach(ids: List<UUID>) =
            ids.forEach { id ->
                if (options.graceful) {
                    lifecycle.stop(
                        id,
                        options.actor,
                        REASON,
                    )
                } else {
                    lifecycle.stopNow(id, options.actor, REASON)
                }
            }

        private fun nextBatch(state: Map<String, String>): RollResult {
            // The queue is as old as the phase, and servers that ended since need no replacement any more.
            val waiting = state.list(QUEUE)
            val records = waiting.associateWith { servers.get(idOf(it))?.value }
            val unrecorded = unrecorded(waiting.filter { records[it] == null })
            val queue = waiting.filter { records[it]?.let(::needsReplacing) ?: (it in unrecorded) }
            if (queue.isEmpty()) {
                return RollResult.Running(
                    state.filterKeys { it == BROKEN } + mapOf(PHASE to (phase + 1).toString(), STAGE to START),
                    phase + 1,
                    "$label done",
                )
            }
            val batch = queue.take(options.batchSize)
            val next =
                state +
                    mapOf(
                        QUEUE to queue.drop(batch.size).joinedList(),
                        BATCH to batch.joinedList(),
                        NEW to "",
                        STAGE to stages.first(),
                    )
            return running(next, "$label: ${counted(batch.size, "server")} next")
        }

        private fun needsReplacing(server: Server): Boolean {
            val leaves = options.graceful && server.state == ServerState.DRAINING
            return !leaves && server.state != ServerState.STOPPING && server.state != ServerState.STOPPED
        }

        /** Moves to the stage after [current], or to the next batch after the last one. */
        private fun advance(
            state: Map<String, String>,
            current: String,
            message: String,
        ): RollResult {
            val nextStage = stages.getOrNull(stages.indexOf(current) + 1) ?: return nextBatch(state)
            return running(state + mapOf(STAGE to nextStage, SINCE to clock.millis().toString()), message)
        }

        private fun running(
            state: Map<String, String>,
            message: String,
        ) = RollResult.Running(state, phase, message)

        private fun waited(): Duration =
            Duration.between(Instant.ofEpochMilli(state[SINCE]?.toLong() ?: clock.millis()), clock.instant())
    }

    private fun occupant(groupId: GroupId): UUID? =
        servers
            .listByGroup(groupId)
            .map { it.value }
            .firstOrNull {
                it.state !=
                    ServerState.STOPPING
            }?.id

    private fun entry(
        groupId: String,
        id: UUID,
    ) = "$groupId$SEPARATOR$id"

    private fun groupOf(entry: String) = entry.substringBefore(SEPARATOR)

    private fun idOf(entry: String): UUID = UUID.fromString(entry.substringAfter(SEPARATOR))

    private companion object {
        const val PHASE = "phase"
        const val STAGE = "stage"
        const val QUEUE = "queue"
        const val BATCH = "batch"
        const val NEW = "new"
        const val SINCE = "since"
        const val BROKEN = "broken"
        const val SEPARATOR = "/"
        const val REASON = "restart"

        const val START = "start"
        const val PLAN = "plan"
        const val REPLACE = "replace"
        const val WAIT_NEW = "wait-new"
        const val STOP = "stop"
        const val WAIT_OLD = "wait-old"

        // PLAN must precede REPLACE in both orders: replacement ids are fixed before anything is requested.
        val REPLACE_FIRST = listOf(PLAN, REPLACE, WAIT_NEW, STOP, WAIT_OLD)
        val STOP_FIRST = listOf(STOP, WAIT_OLD, PLAN, REPLACE, WAIT_NEW)

        val STOP_TIMEOUT: Duration = Duration.ofMinutes(10)

        /** The least a server that drains gets, whatever its group's drain timeout is. */
        val GRACEFUL_STOP_TIMEOUT: Duration = Duration.ofHours(2)
    }
}
