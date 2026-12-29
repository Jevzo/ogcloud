package io.ogwars.cloud.api.cases

import io.ogwars.cloud.api.audit.AuditNotes
import io.ogwars.cloud.api.audit.CurrentActor
import io.ogwars.cloud.api.events.Announcements
import io.ogwars.cloud.api.punishments.ModeratorView
import io.ogwars.cloud.api.punishments.toView
import io.ogwars.cloud.api.web.ApiArea
import io.ogwars.cloud.api.web.Cursors
import io.ogwars.cloud.api.web.Page
import io.ogwars.cloud.api.web.Requires
import io.ogwars.cloud.domain.audit.AuditFilter
import io.ogwars.cloud.domain.common.IdGenerator
import io.ogwars.cloud.domain.moderation.Case
import io.ogwars.cloud.domain.moderation.CaseComment
import io.ogwars.cloud.domain.moderation.CaseFile
import io.ogwars.cloud.domain.moderation.CaseFilter
import io.ogwars.cloud.domain.moderation.CaseHolder
import io.ogwars.cloud.domain.moderation.CaseOutcome
import io.ogwars.cloud.domain.moderation.CaseReport
import io.ogwars.cloud.domain.moderation.CaseState
import io.ogwars.cloud.domain.moderation.ChatLine
import io.ogwars.cloud.domain.moderation.TeamText
import io.ogwars.cloud.domain.store.CaseStore
import io.ogwars.cloud.domain.user.ApiPermission
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.Instant
import java.util.UUID

data class CaseView(
    val id: UUID,
    /** What people call it: #12. */
    val number: Long,
    /** Whom it is about. */
    val playerUuid: UUID,
    val playerName: String,
    val state: CaseState,
    /** How many reports it has. */
    val reports: Int,
    /** Each once, the first one reported first. */
    val reasons: List<String>,
    val openedAt: Instant,
    /** Who works on it, at the dashboard or in game. */
    val holder: ModeratorView?,
    @field:Schema(description = "Whether the caller works on it, also when they took it in game")
    val mine: Boolean,
    val takenAt: Instant?,
    val closedAt: Instant?,
    val closedBy: ModeratorView?,
    val outcome: CaseOutcome?,
)

/** As [viewer] sees it, if anybody in particular does. */
fun Case.toView(viewer: CaseHolder?) =
    CaseView(
        id,
        number,
        playerUuid,
        playerName,
        state,
        reports,
        reasons,
        openedAt,
        holder?.who?.toView(),
        viewer != null && isHeldBy(viewer),
        takenAt,
        closing?.at,
        closing?.by?.toView(),
        closing?.outcome,
    )

data class CaseReportView(
    val id: UUID,
    /** Null once the reporter was erased, and where no player reported them. */
    val reporterUuid: UUID?,
    val reporterName: String?,
    val reason: String,
    val reportedAt: Instant,
    @field:Schema(
        description =
            "What the player tried to write when a chat rule punished them for it, which is what the case is for " +
                "then; `null` for a report",
    )
    val heldBack: String?,
    @field:Schema(
        description = "The group whose server's plugin reported the player; `null` for a report by a player",
    )
    val pluginGroup: String?,
)

data class CaseChatLineView(
    val id: UUID,
    /** As players know the server, e.g. lobby-789abc. */
    val serverName: String,
    val playerUuid: UUID,
    val playerName: String,
    @field:Schema(description = "Whom a private message went to, empty once they were erased; `null` for public chat")
    val recipientName: String?,
    val text: String,
    val saidAt: Instant,
)

data class CaseCommentView(
    val id: UUID,
    val text: String,
    val writtenBy: ModeratorView,
    val writtenAt: Instant,
)

data class CaseDetailsView(
    val case: CaseView,
    /** The first one first, as with everything below. */
    val reports: List<CaseReportView>,
    @field:Schema(
        description =
            "What was written up to 15 minutes before each report: on the server the reported player was on and " +
                "those they wrote on, and in private between them and the reporter",
    )
    val chat: List<CaseChatLineView>,
    @field:Schema(description = "The chat of the newest report is still being collected, which takes some seconds")
    val chatPending: Boolean,
    /** What moderators wrote for each other. */
    val comments: List<CaseCommentView>,
    /** Pictures and videos they added. */
    val files: List<CaseFileView>,
    val fileLimits: CaseFileLimits,
)

fun CaseReport.toView() = CaseReportView(id, reporterUuid, reporterName, reason, reportedAt, heldBack, pluginGroup)

fun ChatLine.toView() = CaseChatLineView(id, serverName, playerUuid, playerName, recipientName, text, saidAt)

fun CaseComment.toView() = CaseCommentView(id, text, writtenBy.toView(), writtenAt)

data class CaseCounts(
    /** Those nobody works on. */
    val open: Int,
)

data class AssigneeView(
    /** Names them for `assign`. */
    val who: ModeratorView,
    /** On the network or at the dashboard right now. */
    val around: Boolean,
)

data class AssignCaseRequest(
    @field:Schema(description = "One of `assignees`, as the audit log names people, e.g. `user:0192…`")
    val assignee: String,
)

data class CloseCaseRequest(
    val outcome: CaseOutcome,
)

data class CreateCaseCommentRequest(
    @field:Schema(minLength = 1, maxLength = TeamText.MAX_LENGTH)
    val text: String,
)

const val CASES_PATH = "/api/v1/cases"

const val ONLY_ONES_OWN = "Only one's own; holders of `moderation:configure` can delete those of others too."

private const val ONE_AT_A_TIME =
    "One moderator at a time works on a case. Holders of `moderation:configure` can do this to the cases of others."

@Tag(name = ApiArea.MODERATION)
@RestController
@RequestMapping(CASES_PATH)
class CaseController(
    private val cases: Cases,
    private val store: CaseStore,
    private val workers: CaseWorkers,
    private val joins: CaseJoins,
    private val files: CaseFiles,
    private val announcements: Announcements,
    private val actors: CurrentActor,
    private val notes: AuditNotes,
    private val ids: IdGenerator,
    private val clock: Clock,
) {
    @Operation(
        summary = "List the cases",
        description = "What players reported, the newest first. One about the caller's own player is left out.",
    )
    @Requires(ApiPermission.MODERATION_READ)
    @GetMapping
    fun list(
        @Parameter(description = "Every state when left out")
        @RequestParam state: Set<CaseState>?,
        @RequestParam playerUuid: UUID?,
        @Parameter(description = "How the reported player's name begins")
        @RequestParam name: String?,
        @Parameter(description = "`true` for those the caller works on")
        @RequestParam mine: Boolean?,
        @RequestParam cursor: String?,
        @RequestParam limit: Int?,
    ): Page<CaseView> {
        val viewer = caller().holder
        val filter =
            CaseFilter(
                states = state?.ifEmpty { null } ?: CaseState.entries.toSet(),
                playerUuid = playerUuid,
                namePrefix = name?.takeIf(String::isNotBlank),
                heldBy = viewer.takeIf { mine == true },
            )
        val page = cases.list(viewer, filter, cursor?.let(Cursors::decode), Cursors.limit(limit))
        return Page(page.items.map { it.toView(viewer) }, page.nextCursor)
    }

    @Operation(summary = "Count the cases that wait")
    @Requires(ApiPermission.MODERATION_READ)
    @GetMapping("/counts")
    fun counts(
        @Parameter(description = "`true` when nobody looks at the answer: the caller then does not count as around")
        @RequestParam(defaultValue = "false") background: Boolean,
    ): CaseCounts {
        val viewer = workers.caller(actors.current(), looking = !background).holder
        return CaseCounts(cases.count(viewer, CaseFilter(states = setOf(CaseState.OPEN))))
    }

    @Operation(summary = "Get a case with its reports, chat, comments and files")
    @Requires(ApiPermission.MODERATION_READ)
    @GetMapping("/{id}")
    fun get(
        @PathVariable id: UUID,
    ): CaseDetailsView {
        val viewer = caller().holder
        val case = cases.get(viewer, id)
        val reports = store.reports(id)
        return CaseDetailsView(
            case.toView(viewer),
            reports.map(CaseReport::toView),
            store.chat(id).map(ChatLine::toView),
            chatPending = reports.any { !it.chatAdded },
            store.comments(id).map(CaseComment::toView),
            files.list(id).map(CaseFile::toView),
            files.limits.run { CaseFileLimits(maxSize.toBytes(), maxPerCase) },
        )
    }

    @Operation(summary = "Take a case", description = ONE_AT_A_TIME)
    @Requires(ApiPermission.MODERATION_WRITE)
    @PostMapping("/{id}/take")
    fun take(
        @PathVariable id: UUID,
    ): CaseView = caller().let { cases.take(it, id).toView(it.holder) }

    @Operation(summary = "Give a case back", description = "Somebody else can take it then. $ONE_AT_A_TIME")
    @Requires(ApiPermission.MODERATION_WRITE)
    @PostMapping("/{id}/release")
    fun release(
        @PathVariable id: UUID,
    ): CaseView = caller().let { cases.release(it, id).toView(it.holder) }

    @Operation(
        summary = "List who can be given a case",
        description = "Dashboard users with `moderation:write`, and players online with `ogcloud.mod.reports`.",
    )
    @Requires(ApiPermission.MODERATION_WRITE)
    @GetMapping("/{id}/assignees")
    fun assignees(
        @PathVariable id: UUID,
    ): List<AssigneeView> {
        val case = cases.get(caller().holder, id)
        return workers.assignees().filter { it.holder.player != case.playerUuid }.map {
            AssigneeView(it.holder.who.toView(), it.around)
        }
    }

    @Operation(summary = "Hand a case to somebody else", description = ONE_AT_A_TIME)
    @Requires(ApiPermission.MODERATION_WRITE)
    @PostMapping("/{id}/assign")
    fun assign(
        @PathVariable id: UUID,
        @RequestBody request: AssignCaseRequest,
    ): CaseView {
        val worker = caller()
        val to =
            workers
                .assignees()
                .map { it.holder }
                .find { it.who.actor.toString() == request.assignee }
                ?: throw cases.notModerator(request.assignee)
        notes.details(mapOf("assignee" to request.assignee))
        return cases.assign(worker, id, to).toView(worker.holder)
    }

    @Operation(
        summary = "Close a case",
        description =
            "Whoever reported the player hears that it was dealt with, or that nothing was found. A later report " +
                "opens a new case. $ONE_AT_A_TIME",
    )
    @Requires(ApiPermission.MODERATION_WRITE)
    @PostMapping("/{id}/close")
    fun close(
        @PathVariable id: UUID,
        @RequestBody request: CloseCaseRequest,
    ): CaseView {
        notes.details(mapOf("outcome" to request.outcome.name))
        return caller().let { cases.close(it, id, request.outcome).toView(it.holder) }
    }

    @Operation(
        summary = "Join the player a case is about",
        description =
            "Takes the caller's linked Minecraft account, which has to be on the network and needs the rank " +
                "permission `ogcloud.mod.vanish`, to the player's server and beside them. Only the team sees it " +
                "from then on, until it shows itself again with `/ogcloud vanish`.",
    )
    @Requires(ApiPermission.MODERATION_WRITE)
    @PostMapping("/{id}/join")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun join(
        @PathVariable id: UUID,
    ) {
        joins.join(caller(), id)
    }

    @Operation(summary = "Write a comment on a case", description = "Only the team reads it.")
    @Requires(ApiPermission.MODERATION_WRITE)
    @PostMapping("/{id}/comments")
    @ResponseStatus(HttpStatus.CREATED)
    fun comment(
        @PathVariable id: UUID,
        @RequestBody request: CreateCaseCommentRequest,
    ): CaseCommentView {
        val worker = caller()
        val case = cases.get(worker.holder, id)
        val text = TeamText.of(request.text).also(TeamText::requireValid)
        val comment = store.addComment(CaseComment(ids.next(), id, text, worker.holder.who, clock.instant()))
        notes.details(mapOf("comment" to comment.id.toString()))
        announcements.case(worker.actor, case)
        return comment.toView()
    }

    @Operation(summary = "Delete a comment on a case", description = ONLY_ONES_OWN)
    @Requires(ApiPermission.MODERATION_WRITE)
    @DeleteMapping("/{id}/comments/{comment}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun deleteComment(
        @PathVariable id: UUID,
        @PathVariable comment: UUID,
    ) {
        val worker = caller()
        val case = cases.get(worker.holder, id)
        val written = store.comments(id).find { it.id == comment }?.also { worker.requireMayDelete(it.writtenBy) }
        if (written == null || !store.deleteComment(id, comment)) {
            throw NoSuchElementException("Comment $comment does not exist")
        }
        announcements.case(worker.actor, case)
    }

    @Operation(
        summary = "Delete a case",
        description = "Its reports, chat, comments and files go with it; what the player got for it stays.",
    )
    @Requires(ApiPermission.MODERATION_CONFIGURE)
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(
        @PathVariable id: UUID,
    ) {
        // Once the case is gone, only this says from whom the log keeps its entries.
        notes.details(mapOf(AuditFilter.PLAYER to files.deleteCase(caller(), id).playerUuid.toString()))
    }

    private fun caller() = workers.caller(actors.current())
}
