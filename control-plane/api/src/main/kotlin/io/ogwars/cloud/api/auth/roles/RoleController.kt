package io.ogwars.cloud.api.auth.roles

import io.ogwars.cloud.api.audit.AuditNotes
import io.ogwars.cloud.api.audit.CurrentActor
import io.ogwars.cloud.api.web.ApiArea
import io.ogwars.cloud.api.web.Requires
import io.ogwars.cloud.domain.store.Revisioned
import io.ogwars.cloud.domain.user.AccountNames
import io.ogwars.cloud.domain.user.ApiPermission
import io.ogwars.cloud.domain.user.Role
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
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

data class RoleView(
    val id: String,
    val name: String,
    val builtIn: Boolean,
    val permissions: List<String>,
    val version: Long,
)

data class CreateRoleRequest(
    @field:Schema(pattern = Role.ID_PATTERN)
    val id: String,
    @field:Schema(minLength = 1, maxLength = AccountNames.MAX_NAME)
    val name: String,
    val permissions: List<String>,
)

data class UpdateRoleRequest(
    @field:Schema(minLength = 1, maxLength = AccountNames.MAX_NAME)
    val name: String,
    val permissions: List<String>,
    val version: Long,
)

private fun Revisioned<Role>.toView() =
    RoleView(
        value.id,
        value.name,
        value.builtIn,
        value.permissions
            .map {
                it.scope
            }.sorted(),
        revision,
    )

@Tag(name = ApiArea.ROLES)
@RestController
@RequestMapping("/api/v1/roles")
class RoleController(
    private val roles: RoleManagement,
    private val actors: CurrentActor,
    private val notes: AuditNotes,
) {
    @Operation(summary = "List the roles")
    @Requires(ApiPermission.ROLES_READ)
    @GetMapping
    fun list(): List<RoleView> = roles.list().map { it.toView() }

    /** The permission catalog (D-0092). */
    @Operation(summary = "List every permission a role can have")
    @Requires(ApiPermission.ROLES_READ)
    @GetMapping("/permissions")
    fun permissions(): List<String> = ApiPermission.entries.map { it.scope }

    @Operation(summary = "Create a role", description = "Only owners can.")
    @Requires(ApiPermission.ROLES_WRITE)
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun create(
        @RequestBody request: CreateRoleRequest,
    ): RoleView {
        notes.target(request.id)
        notes.details(mapOf("permissions" to request.permissions.joinToString()))
        return roles.create(actors.current(), request.id, request.name, request.permissions).toView()
    }

    @Operation(summary = "Change a role", description = "Only owners can.")
    @Requires(ApiPermission.ROLES_WRITE)
    @PutMapping("/{id}")
    fun update(
        @PathVariable id: String,
        @RequestBody request: UpdateRoleRequest,
    ): RoleView {
        val before = roles.get(id).toView()
        return roles.update(actors.current(), id, request.version, request.name, request.permissions).toView().also {
            notes.changed(before, it)
        }
    }

    @Operation(summary = "Delete a role", description = "Only owners can.")
    @Requires(ApiPermission.ROLES_WRITE)
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(
        @PathVariable id: String,
    ) = roles.delete(actors.current(), id)
}
