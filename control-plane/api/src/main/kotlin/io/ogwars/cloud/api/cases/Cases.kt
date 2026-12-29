package io.ogwars.cloud.api.cases

import io.ogwars.cloud.api.events.Announcements
import io.ogwars.cloud.api.punishments.ActingModerators
import io.ogwars.cloud.api.web.Cursors
import io.ogwars.cloud.api.web.Page
import io.ogwars.cloud.api.web.RefusedException
import io.ogwars.cloud.contracts.NodeErrors
import io.ogwars.cloud.contracts.PermissionNodes
import io.ogwars.cloud.contracts.events.v1.CaseAssigned
import io.ogwars.cloud.contracts.events.v1.CaseChanged
import io.ogwars.cloud.contracts.events.v1.CaseFreed
import io.ogwars.cloud.contracts.events.v1.CaseReported
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.audit.ActorType
import io.ogwars.cloud.domain.common.IdGenerator
import io.ogwars.cloud.domain.moderation.Case
import io.ogwars.cloud.domain.moderation.CaseClosing
import io.ogwars.cloud.domain.moderation.CaseFilter
import io.ogwars.cloud.domain.moderation.CaseHolder
import io.ogwars.cloud.domain.moderation.CaseOutcome
import io.ogwars.cloud.domain.moderation.CaseState
import io.ogwars.cloud.domain.moderation.ChatRule
import io.ogwars.cloud.domain.player.Player
import io.ogwars.cloud.domain.punishment.Moderator
import io.ogwars.cloud.domain.store.AlreadyReportedException
import io.ogwars.cloud.domain.store.CaseStore
import io.ogwars.cloud.domain.store.ConflictException
import io.ogwars.cloud.domain.store.NetworkSettingsStore
import io.ogwars.cloud.domain.store.NewReport
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.SessionStore
import io.ogwars.cloud.domain.store.retryOnStale
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.http.HttpStatus
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** `ogcloud.reports.*` */
@ConfigurationProperties("ogcloud.reports")
data class ReportProperties(
    /** How many a player may send within [window]. */
    val allowed: Int = 3,
    val window: Duration = Duration.ofMinutes(10),
    /** Whoever left longer ago than this can no longer be reported. */
    val reportableFor: Duration = Duration.ofHours(1),
) {
    init {
        require(allowed > 0) { "At least one report must be allowed" }
        require(window.isPositive && reportableFor.isPositive) { "The report times must be positive" }
    }
}

/** Somebody who works on cases; whoever [overrules] may do so to those of others too. */
data class CaseWorker(
    val holder: CaseHolder,
    val overrules: Boolean = false,
) {
    val actor: Actor get() = holder.who.actor

    /** What the team writes or adds for each other is deleted by whoever did, or by whoever [overrules] (D-0369). */
    fun requireMayDelete(author: Moderator) {
        if (overrules || author.actor == actor) return
        throw AccessDeniedException(
            "Only whoever wrote or added this can delete it, or holders of moderation:configure",
        )
    }
}

/**
 * Reports by players, and the cases they become (D-0363). The dashboard and the game work on them alike: one moderator
 * at a time, and nobody learns of a case about themselves. Whoever repeats what is done already changes nothing.
 */
@Service
class Cases(
    private val cases: CaseStore,
    private val players: PlayerStore,
    private val sessions: SessionStore,
    private val network: NetworkSettingsStore,
    private val moderators: ActingModerators,
    private val outcomes: ReportOutcomes,
    private val announcements: Announcements,
    private val ids: IdGenerator,
    private val clock: Clock,
    private val properties: ReportProperties,
) {
    fun list(
        viewer: CaseHolder,
        filter: CaseFilter,
        before: UUID?,
        limit: Int,
    ): Page<Case> = Cursors.page(cases.list(filter.copy(notAbout = viewer.player), before, limit + 1), limit) { it.id }

    fun count(
        viewer: CaseHolder,
        filter: CaseFilter,
    ): Int = cases.count(filter.copy(notAbout = viewer.player))

    fun get(
        viewer: CaseHolder,
        id: UUID,
    ): Case = cases.find(id).visibleTo(viewer) ?: throw unknown("Case $id does not exist")

    fun getByNumber(
        viewer: CaseHolder,
        number: Long,
    ): Case = cases.findByNumber(number).visibleTo(viewer) ?: throw unknown("Case #$number does not exist")

    /** Not one that is closed. */
    fun unfinished(
        viewer: CaseHolder,
        id: UUID,
    ): Case = get(viewer, id).also { if (it.state == CaseState.CLOSED) throw closed(it) }

    private fun Case?.visibleTo(viewer: CaseHolder) = this?.takeUnless { it.playerUuid == viewer.player }

    /** What a player tells the team about another one. */
    fun report(
        id: UUID,
        reporter: UUID,
        playerName: String,
        reason: String,
    ): Case {
        cases.findByReport(id)?.let { return it }
        val now = clock.instant()
        val configured =
            network
                .load()
                .value.moderation.reportReasons
                .find { it.equals(reason, ignoreCase = true) }
                ?: throw refused(
                    HttpStatus.NOT_FOUND,
                    NodeErrors.UNKNOWN_REASON,
                    "Nobody can be reported for '$reason'",
                )
        val player = reportable(reporter, playerName, now)
        if (cases.countReports(reporter, now.minus(properties.window)) >= properties.allowed) {
            throw refused(HttpStatus.TOO_MANY_REQUESTS, NodeErrors.RATE_LIMITED, "Too many reports; try again later")
        }
        val case = add(player, NewReport(id, reporter, configured, now, serverOf(player)))
        announceReport(Actor(ActorType.PLAYER, reporter.toString()), case, configured, players.find(reporter)?.name)
        return case
    }

    /**
     * What a plugin on one of [group]'s servers noticed (D-0364). A game server names itself, since the player may be gone
     * by now; a proxy cannot say where they were.
     */
    fun reportByPlugin(
        id: UUID,
        actor: Actor,
        group: String,
        serverId: UUID?,
        player: Player,
        reason: String,
    ): Case {
        cases.findByReport(id)?.let { return it }
        val report =
            NewReport(id, reporter = null, reason, clock.instant(), serverId ?: serverOf(player), pluginGroup = group)
        return add(player, report).also { announceReport(actor, it, reason, pluginGroup = group) }
    }

    private fun serverOf(player: Player): UUID? = sessions.get(player.uuid)?.value?.serverId

    private fun add(
        player: Player,
        report: NewReport,
    ): Case =
        try {
            cases.report(ids.next(), player.uuid, report)
        } catch (e: AlreadyReportedException) {
            throw refused(HttpStatus.CONFLICT, NodeErrors.ALREADY_REPORTED, e.message.orEmpty())
        }

    /** What the chat filter punished the player for; [announceReport] tells the team once that is done (D-0366). */
    fun reportHeldBack(
        id: UUID,
        player: Player,
        rule: ChatRule,
        text: String,
        serverId: UUID,
    ): Case {
        val report = NewReport(id, reporter = null, rule.name, clock.instant(), serverId, heldBack = text)
        return cases.report(ids.next(), player.uuid, report)
    }

    /** [reporterName] is null when no player reported them. */
    fun announceReport(
        actor: Actor,
        case: Case,
        reason: String,
        reporterName: String? = null,
        pluginGroup: String? = null,
    ) {
        val news =
            CaseReported
                .newBuilder()
                .setReporterName(reporterName.orEmpty())
                .setPluginGroup(pluginGroup.orEmpty())
                .setReason(reason)
                .setReports(case.reports)
                .setModerator(
                    case.holder
                        ?.who
                        ?.name
                        .orEmpty(),
                )
        announcements.case(actor, case) { setReported(news) }
    }

    private fun reportable(
        reporter: UUID,
        playerName: String,
        now: Instant,
    ): Player {
        val player =
            players.findByName(playerName)
                ?: throw refused(HttpStatus.NOT_FOUND, NodeErrors.UNKNOWN_PLAYER, "$playerName was never seen")
        if (player.uuid == reporter) {
            throw refused(HttpStatus.CONFLICT, NodeErrors.OWN_REPORT, "Nobody can report themselves")
        }
        // Since a moderator hid, nobody but the team saw them, whenever they came or left.
        val hiddenSince = player.hiddenSince?.takeIf { moderators.isAllowed(player, PermissionNodes.MOD_VANISH) }
        val gone = (hiddenSince ?: player.lastSeenAt).isBefore(now.minus(properties.reportableFor))
        if (gone && (hiddenSince != null || sessions.get(player.uuid) == null)) {
            val message = "${player.name} was not online for a while"
            throw refused(HttpStatus.CONFLICT, NodeErrors.NOT_SEEN_LATELY, message)
        }
        return player
    }

    fun take(
        worker: CaseWorker,
        id: UUID,
    ): Case =
        change(worker, id) { case ->
            when {
                case.isHeldBy(worker.holder) -> null
                case.state == CaseState.OPEN || worker.overrules -> hold(case, worker.holder)
                else -> throw refused(HttpStatus.CONFLICT, NodeErrors.CASE_TAKEN, takenMessage(case))
            }
        }

    /** Gives it back, so somebody else can take it. */
    fun release(
        worker: CaseWorker,
        id: UUID,
    ): Case =
        change(worker, id, { setFreed(CaseFreed.getDefaultInstance()) }) { case ->
            if (case.state == CaseState.OPEN) return@change null
            requireTheirs(worker, case)
            hold(case, null)
        }

    fun assign(
        worker: CaseWorker,
        id: UUID,
        to: CaseHolder,
    ): Case {
        val news: CaseChanged.Builder.() -> Unit = {
            to.player?.let { setAssigned(CaseAssigned.newBuilder().setPlayerUuid(it.toString())) }
        }
        return change(worker, id, news) { case ->
            if (case.isHeldBy(to)) return@change null
            if (case.state != CaseState.OPEN) requireTheirs(worker, case)
            if (case.playerUuid == to.player) throw notModerator(to.who.name)
            hold(case, to)
        }
    }

    fun close(
        worker: CaseWorker,
        id: UUID,
        outcome: CaseOutcome,
    ): Case {
        val closed =
            change(worker, id, closedToo = true) { case ->
                val before = case.closing
                if (before != null) {
                    if (before.by.actor == worker.actor && before.outcome == outcome) return@change null
                    throw closed(case)
                }
                requireTheirs(worker, case)
                cases.close(case.id, case.version, CaseClosing(clock.instant(), worker.holder.who, outcome))
            }
        outcomes.tellOnline(closed)
        return closed
    }

    private fun hold(
        case: Case,
        holder: CaseHolder?,
    ) = cases.hold(case.id, case.version, holder, clock.instant())

    /** Applies [act] to the case as it is now, and again if somebody was faster; null leaves it as it is. */
    private fun change(
        worker: CaseWorker,
        id: UUID,
        news: CaseChanged.Builder.() -> Unit = {},
        closedToo: Boolean = false,
        act: (Case) -> Case?,
    ): Case {
        var changed = false
        val result =
            retryOnStale(ATTEMPTS) {
                val case = if (closedToo) get(worker.holder, id) else unfinished(worker.holder, id)
                act(case).also { changed = it != null } ?: case
            } ?: throw ConflictException("Case $id kept changing; try again")
        if (changed) announcements.case(worker.actor, result, news)
        return result
    }

    fun delete(
        worker: CaseWorker,
        id: UUID,
    ): Case {
        val case = get(worker.holder, id)
        cases.delete(id)
        announcements.case(worker.actor, case)
        return case
    }

    private fun requireTheirs(
        worker: CaseWorker,
        case: Case,
    ) {
        if (case.isHeldBy(worker.holder) || worker.overrules) return
        val message = if (case.holder == null) "Take case #${case.number} first" else takenMessage(case)
        throw refused(HttpStatus.CONFLICT, NodeErrors.CASE_NOT_YOURS, message)
    }

    private fun takenMessage(case: Case) = "${case.holder?.who?.name ?: "Somebody"} works on case #${case.number}"

    private fun closed(case: Case) =
        refused(HttpStatus.CONFLICT, NodeErrors.UNKNOWN_CASE, "Case #${case.number} is closed")

    private fun unknown(message: String) = refused(HttpStatus.NOT_FOUND, NodeErrors.UNKNOWN_CASE, message)

    fun notModerator(name: String?) =
        refused(HttpStatus.CONFLICT, NodeErrors.NOT_MODERATOR, "${name ?: "Whoever that is"} cannot work on this case")

    private fun refused(
        status: HttpStatus,
        code: String,
        message: String,
    ) = RefusedException(status, code, message)

    private companion object {
        const val ATTEMPTS = 3
    }
}
