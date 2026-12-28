package io.ogwars.cloud.api.groups

import io.ogwars.cloud.api.audit.AuditNotes
import io.ogwars.cloud.api.audit.CurrentActor
import io.ogwars.cloud.api.jobs.JobView
import io.ogwars.cloud.api.jobs.toView
import io.ogwars.cloud.api.web.ApiArea
import io.ogwars.cloud.api.web.REPLACES_ALL
import io.ogwars.cloud.api.web.Requires
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.user.ApiPermission
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

const val GROUPS_PATH = "/api/v1/groups"

@Tag(name = ApiArea.GROUPS)
@RestController
@RequestMapping(GROUPS_PATH)
class GroupController(
    private val groups: GroupManagement,
    private val actors: CurrentActor,
    private val notes: AuditNotes,
) {
    @Operation(summary = "List the groups")
    @Requires(ApiPermission.GROUPS_READ)
    @GetMapping
    fun list(): List<GroupView> = groups.list().map { it.toView() }

    /** Soft-deleted groups, restorable until their purge. */
    @Operation(summary = "List deleted groups that can still be restored")
    @Requires(ApiPermission.GROUPS_READ)
    @GetMapping("/deleted")
    fun deleted(): List<DeletedGroupView> = groups.deleted().map { it.toView() }

    @Operation(summary = "Get a group")
    @Requires(ApiPermission.GROUPS_READ)
    @GetMapping("/{id}")
    fun get(
        @PathVariable id: String,
    ): GroupView = groups.get(GroupId(id)).toView()

    @Operation(summary = "Create a group")
    @Requires(ApiPermission.GROUPS_WRITE)
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun create(
        @RequestBody request: CreateGroupRequest,
    ): GroupView {
        notes.target(request.id)
        return groups.create(actors.current(), GroupId(request.id), request.type, request.settings).toView()
    }

    @Operation(summary = "Change a group's settings", description = REPLACES_ALL)
    @Requires(ApiPermission.GROUPS_WRITE)
    @PutMapping("/{id}")
    fun update(
        @PathVariable id: String,
        @RequestBody request: UpdateGroupRequest,
    ): GroupView {
        val group = GroupId(id)
        val before = groups.get(group).toView()
        return groups.update(actors.current(), group, request.version, request.settings).toView().also {
            notes.changed(before.settings, it.settings)
        }
    }

    @Operation(summary = "Start or end a group's maintenance")
    @Requires(ApiPermission.GROUPS_WRITE)
    @PutMapping("/{id}/maintenance")
    fun setMaintenance(
        @PathVariable id: String,
        @RequestBody request: MaintenanceRequest,
    ): GroupView {
        val group = GroupId(id)
        val before = groups.get(group).toView()
        return groups.setMaintenance(actors.current(), group, request.enabled).toView().also {
            notes.changed(before.settings, it.settings)
        }
    }

    @Operation(summary = "Delete a group", description = "It can be restored for 7 days.")
    @Requires(ApiPermission.GROUPS_WRITE)
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun delete(
        @PathVariable id: String,
    ): JobView = groups.delete(actors.current(), GroupId(id)).toView()

    @Operation(summary = "Restore a deleted group")
    @Requires(ApiPermission.GROUPS_WRITE)
    @PostMapping("/{id}/restore")
    fun restore(
        @PathVariable id: String,
    ): GroupView = groups.restore(actors.current(), GroupId(id)).toView()

    @Operation(summary = "Replace all of a group's servers", description = "The group has to be in maintenance.")
    @Requires(ApiPermission.GROUPS_WRITE)
    @PostMapping("/{id}/restart")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun restart(
        @PathVariable id: String,
        @RequestBody request: RestartRequest,
    ): JobView = groups.restart(actors.current(), GroupId(id), request.batchSize).toView()
}
