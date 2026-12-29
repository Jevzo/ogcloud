package io.ogwars.cloud.api.logs

import io.ogwars.cloud.api.audit.CurrentActor
import io.ogwars.cloud.api.punishments.ActingModerators
import io.ogwars.cloud.api.web.ApiArea
import io.ogwars.cloud.api.web.Cursors
import io.ogwars.cloud.api.web.Page
import io.ogwars.cloud.api.web.Requires
import io.ogwars.cloud.api.web.orLeftOut
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.audit.AuditEntry
import io.ogwars.cloud.domain.audit.AuditFilter
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.scaling.ScalingAction
import io.ogwars.cloud.domain.scaling.ScalingLogEntry
import io.ogwars.cloud.domain.scaling.ScalingReason
import io.ogwars.cloud.domain.store.AuditLogStore
import io.ogwars.cloud.domain.store.ScalingLogStore
import io.ogwars.cloud.domain.user.ApiPermission
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.UUID

data class AuditEntryView(
    val id: UUID,
    val occurredAt: Instant,
    /** e.g. `user:0192…`; pseudonymised after a privacy erasure (D-0049). */
    val actor: String,
    val action: String,
    val targetType: String,
    val targetId: String,
    /** The changed fields, or what a command or a move said beside its target (D-0330). */
    val metadata: Map<String, String>,
)

data class ScalingLogView(
    val id: UUID,
    val occurredAt: Instant,
    val groupId: String,
    val action: ScalingAction,
    val serverId: UUID?,
    val reason: ScalingReason,
)

fun ScalingLogEntry.toView() = ScalingLogView(id, occurredAt, groupId.value, action, serverId, reason)

fun AuditEntry.toView() = AuditEntryView(id, occurredAt, actor.toString(), action, targetType, targetId, metadata)

/** The audit and scaling logs, newest first (D-0104); retention trims them (D-0043). */
@Tag(name = ApiArea.ACTIVITY)
@RestController
@RequestMapping("/api/v1/logs")
class LogController(
    private val audit: AuditLogStore,
    private val scaling: ScalingLogStore,
    private val moderators: ActingModerators,
    private val actors: CurrentActor,
) {
    @Operation(
        summary = "List who changed what",
        description = "Without what was done on cases and notes about the caller's own Minecraft account.",
    )
    @Requires(ApiPermission.LOGS_READ)
    @GetMapping("/audit")
    fun audit(
        @Parameter(description = "Who did it, as the entries show it: such as `user:<id>` or `client:<id>`.")
        @RequestParam actor: String?,
        @RequestParam action: String?,
        @RequestParam targetType: String?,
        @RequestParam targetId: String?,
        @RequestParam from: Instant?,
        @RequestParam until: Instant?,
        @RequestParam cursor: String?,
        @RequestParam limit: Int?,
    ): Page<AuditEntryView> {
        val filter =
            AuditFilter(
                actor.orLeftOut()?.let(Actor::parse),
                action.orLeftOut(),
                targetType.orLeftOut(),
                targetId.orLeftOut(),
                from,
                until,
                moderators.caller(actors.current()).player,
            )
        val size = Cursors.limit(limit)
        val page = Cursors.page(audit.list(filter, cursor?.let(Cursors::decode), size + 1), size) { it.id }
        return Page(page.items.map { it.toView() }, page.nextCursor)
    }

    @Operation(summary = "List what the autoscaler did")
    @Requires(ApiPermission.LOGS_READ)
    @GetMapping("/scaling")
    fun scaling(
        @RequestParam groupId: String?,
        @RequestParam cursor: String?,
        @RequestParam limit: Int?,
    ): Page<ScalingLogView> {
        val size = Cursors.limit(limit)
        val page =
            Cursors.page(
                scaling.list(groupId.orLeftOut()?.let(::GroupId), cursor?.let(Cursors::decode), size + 1),
                size,
            ) { it.id }
        return Page(page.items.map { it.toView() }, page.nextCursor)
    }
}
