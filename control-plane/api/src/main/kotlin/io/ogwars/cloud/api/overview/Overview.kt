package io.ogwars.cloud.api.overview

import io.ogwars.cloud.api.logs.ScalingLogView
import io.ogwars.cloud.api.logs.toView
import io.ogwars.cloud.api.web.ApiArea
import io.ogwars.cloud.api.web.Requires
import io.ogwars.cloud.api.web.orLeftOut
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.overview.GroupLoad
import io.ogwars.cloud.domain.overview.LoadHistory
import io.ogwars.cloud.domain.problem.PlatformProblem
import io.ogwars.cloud.domain.problem.StandingProblem
import io.ogwars.cloud.domain.server.ServerState
import io.ogwars.cloud.domain.store.CrashFailureStore
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.LoadHistoryStore
import io.ogwars.cloud.domain.store.NetworkSettingsStore
import io.ogwars.cloud.domain.store.ProblemStore
import io.ogwars.cloud.domain.store.ScalingLogStore
import io.ogwars.cloud.domain.store.ServerStateStore
import io.ogwars.cloud.domain.store.SessionStore
import io.ogwars.cloud.domain.store.UnsavedWorldStore
import io.ogwars.cloud.domain.user.ApiPermission
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.Duration
import java.time.Instant

data class StartFailureView(
    val at: Instant,
    /** In Kubernetes' or OgCloud's words, for example "server exited with 137 (OOMKilled)". */
    val reason: String,
)

data class GroupOverview(
    val id: String,
    val type: GroupType,
    val maintenance: Boolean,
    /** Latched by the crash-loop breaker until resumed. */
    val crashLoopPaused: Boolean,
    /** Why its newest server never ran, until one does or the paused group is resumed (D-0377). */
    val lastFailure: StartFailureView?,
    /** Its last STATIC server ended without saving its files, so its volume takes no other template yet (D-0320). */
    val saveFailed: Boolean,
    val running: Int,
    /** Requested, preparing or starting. */
    val pending: Int,
    val players: Int,
    /** Players the running servers take at most, those on their way out included, whose players count too. */
    val capacity: Int,
)

/** Something that keeps the platform itself from working (D-0336). */
data class ProblemView(
    val kind: PlatformProblem,
    val since: Instant?,
    /** By [kind]: a topic, the groups concerned, why it fails, or when it last worked. */
    val detail: String?,
)

data class OverviewView(
    val playersOnline: Int,
    val maxPlayers: Int,
    val maintenance: Boolean,
    val eulaAccepted: Boolean,
    val serversByState: Map<ServerState, Int>,
    val groups: List<GroupOverview>,
    val recentScaling: List<ScalingLogView>,
    /** Those that stand right now. */
    val problems: List<ProblemView>,
)

data class LoadPointView(
    val at: Instant,
    /** Online players, or the group's players. */
    val players: Int,
    /** Running servers of the network, or of the group. */
    val running: Int,
)

data class LoadHistoryView(
    /** A minute apart, oldest first. */
    val points: List<LoadPointView>,
)

/** The dashboard's first page (D-0104). */
@Tag(name = ApiArea.OVERVIEW)
@RestController
@RequestMapping("/api/v1/overview")
class OverviewController(
    private val groups: GroupStore,
    private val servers: ServerStateStore,
    private val sessions: SessionStore,
    private val network: NetworkSettingsStore,
    private val failures: CrashFailureStore,
    private val unsaved: UnsavedWorldStore,
    private val scaling: ScalingLogStore,
    private val history: LoadHistoryStore,
    private val problems: ProblemStore,
    private val clock: Clock,
) {
    @Operation(summary = "Get players, servers, groups and problems at a glance")
    @Requires(ApiPermission.OVERVIEW_READ)
    @GetMapping
    fun get(): OverviewView {
        val live = servers.listAll().map { it.value }
        val loads = GroupLoad.byGroup(live)
        val withPlayers = live.filter { it.state in HOLDING_PLAYERS }.groupingBy { it.groupId }.eachCount()
        val settings = network.load().value
        return OverviewView(
            playersOnline = sessions.onlinePlayers().size,
            maxPlayers = settings.maxPlayers,
            maintenance = settings.maintenance,
            eulaAccepted = settings.eulaAccepted,
            serversByState = live.groupingBy { it.state }.eachCount(),
            groups =
                groups.findAll().map { revisioned ->
                    val group = revisioned.value
                    val load = loads[group.id] ?: GroupLoad.NONE
                    GroupOverview(
                        id = group.id.value,
                        type = group.type,
                        maintenance = group.maintenance,
                        crashLoopPaused = failures.isPaused(group.id),
                        lastFailure = failures.last(group.id)?.let { StartFailureView(it.at, it.reason) },
                        saveFailed = unsaved.isMarked(group.id),
                        running = load.running,
                        pending = load.pending,
                        players = load.players,
                        capacity = (withPlayers[group.id] ?: 0) * group.scaling.playersPerServer,
                    )
                },
            recentScaling = scaling.list(groupId = null, before = null, limit = RECENT_SCALING).map { it.toView() },
            problems =
                (listOfNotNull(noLeader()) + problems.standing()).map {
                    ProblemView(it.problem, it.since, it.detail.ifEmpty { null })
                },
        )
    }

    /** Whoever leads the controllers samples the load once a minute, so without samples nobody does. */
    private fun noLeader(): StandingProblem? {
        val now = clock.instant()
        if (history.since(now.minus(LEADER_SILENCE)).isNotEmpty()) return null
        val lastSeen = history.since(now.minus(LoadHistory.KEPT)).lastOrNull()?.at
        return StandingProblem(PlatformProblem.NO_LEADER, lastSeen, detail = "")
    }

    /** The last 24 hours a minute apart (D-0213): the network's online players, or one group's, with running servers. */
    @Operation(summary = "Get players and servers of the last 24 hours", description = "One sample a minute.")
    @Requires(ApiPermission.OVERVIEW_READ)
    @GetMapping("/history")
    fun history(
        @RequestParam groupId: String?,
    ): LoadHistoryView {
        val group = groupId.orLeftOut()?.let(::GroupId)
        if (group != null && groups.find(group) == null) throw NoSuchElementException("Group $group does not exist")
        val samples = history.since(clock.instant().minus(LoadHistory.KEPT))
        val points =
            if (group == null) {
                samples.map { LoadPointView(it.at, it.players, it.groups.values.sumOf { load -> load.running }) }
            } else {
                // A sample without the group predates it, so the series starts when the group was created.
                samples.mapNotNull { sample ->
                    sample.groups[group]?.let { LoadPointView(sample.at, it.players, it.running) }
                }
            }
        return LoadHistoryView(points)
    }

    private companion object {
        const val RECENT_SCALING = 10
        val HOLDING_PLAYERS = setOf(ServerState.RUNNING, ServerState.DRAINING, ServerState.STOPPING)

        /** Three samples: a new leader takes over well within that. */
        val LEADER_SILENCE: Duration = Duration.ofMinutes(3)
    }
}
