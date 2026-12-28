package io.ogwars.cloud.api.auth.users

import io.ogwars.cloud.api.audit.AuditNotes
import io.ogwars.cloud.api.audit.CurrentActor
import io.ogwars.cloud.api.link.MinecraftLinks
import io.ogwars.cloud.api.web.ApiArea
import io.ogwars.cloud.api.web.Cursors
import io.ogwars.cloud.api.web.OWNERS_AMONG_THEMSELVES
import io.ogwars.cloud.api.web.OwnersOnly
import io.ogwars.cloud.api.web.Page
import io.ogwars.cloud.api.web.Requires
import io.ogwars.cloud.api.web.callerPermissions
import io.ogwars.cloud.domain.store.Revisioned
import io.ogwars.cloud.domain.user.ApiPermission
import io.ogwars.cloud.domain.user.WebUser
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
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@Tag(name = ApiArea.USERS)
@RestController
@RequestMapping("/api/v1/users")
class UserController(
    private val users: UserManagement,
    private val links: MinecraftLinks,
    private val actors: CurrentActor,
    private val notes: AuditNotes,
) {
    @Operation(summary = "List the dashboard users")
    @Requires(ApiPermission.USERS_READ)
    @GetMapping
    fun list(
        @RequestParam cursor: String?,
        @RequestParam limit: Int?,
    ): Page<UserView> {
        val size = Cursors.limit(limit)
        val page = Cursors.page(users.list(cursor?.let(Cursors::decode), size + 1), size) { it.value.id }
        return Page(views(page.items), page.nextCursor)
    }

    @Operation(summary = "Get a user")
    @Requires(ApiPermission.USERS_READ)
    @GetMapping("/{id}")
    fun get(
        @PathVariable id: UUID,
    ): UserView = view(users.get(id))

    @Operation(summary = "Add a user")
    @OwnersOnly
    @Requires(ApiPermission.USERS_WRITE)
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun create(
        @RequestBody request: CreateUserRequest,
    ): UserView =
        view(users.create(actors.current(), request.username, request.email, request.password, request.roleId)).also {
            notes.target(it.id)
            notes.details(mapOf("roleId" to it.roleId))
        }

    @Operation(summary = "Change a user", description = "Only owners change a role. $OWNERS_AMONG_THEMSELVES")
    @Requires(ApiPermission.USERS_WRITE)
    @PutMapping("/{id}")
    fun update(
        @PathVariable id: UUID,
        @RequestBody request: UpdateUserRequest,
    ): UserView {
        val before = view(users.get(id))
        val updated =
            users.update(
                actors.current(),
                id,
                request.version,
                request.username,
                request.email,
                request.roleId,
                request.enabled,
            )
        return view(updated).also { notes.changed(before, it, personal = setOf("username", "email")) }
    }

    @Operation(
        summary = "Set a user's password",
        description = "Refused for a user who may do more than the token. $OWNERS_AMONG_THEMSELVES",
    )
    @Requires(ApiPermission.USERS_WRITE)
    @PutMapping("/{id}/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun resetPassword(
        @PathVariable id: UUID,
        @RequestBody request: PasswordRequest,
    ) = users.resetPassword(actors.current(), callerPermissions(), id, request.password)

    @Operation(summary = "Sign a user out everywhere", description = OWNERS_AMONG_THEMSELVES)
    @Requires(ApiPermission.USERS_WRITE)
    @DeleteMapping("/{id}/logins")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun revokeLogins(
        @PathVariable id: UUID,
    ) = users.revokeLogins(actors.current(), id)

    @Operation(summary = "Delete a user", description = OWNERS_AMONG_THEMSELVES)
    @Requires(ApiPermission.USERS_WRITE)
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(
        @PathVariable id: UUID,
    ) = users.delete(actors.current(), id)

    @Operation(summary = "Remove a user's Minecraft link", description = OWNERS_AMONG_THEMSELVES)
    @Requires(ApiPermission.USERS_WRITE)
    @DeleteMapping("/{id}/minecraft-link")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun unlinkMinecraft(
        @PathVariable id: UUID,
    ) = links.unlink(actors.current(), id)

    private fun views(page: List<Revisioned<WebUser>>): List<UserView> {
        val names = links.linkedNames(page.map { it.value })
        return page.map { it.toView(it.value.linkedPlayerUuid?.let(names::get)) }
    }

    private fun view(user: Revisioned<WebUser>) = views(listOf(user)).single()
}
