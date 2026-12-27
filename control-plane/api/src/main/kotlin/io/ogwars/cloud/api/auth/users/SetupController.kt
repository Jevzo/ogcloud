package io.ogwars.cloud.api.auth.users

import io.ogwars.cloud.api.audit.AuditNotes
import io.ogwars.cloud.api.web.Anonymous
import io.ogwars.cloud.api.web.ApiArea
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@Tag(name = ApiArea.SIGN_IN)
@RestController
@RequestMapping("/api/v1/setup")
class SetupController(
    private val setup: Setup,
    private val users: UserManagement,
    private val notes: AuditNotes,
) {
    @Operation(summary = "Ask whether the first owner is still missing")
    @Anonymous
    @GetMapping
    fun status(): SetupStatus = SetupStatus(setup.pending())

    @Operation(summary = "Create the first owner with the setup token")
    @Anonymous
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun complete(
        @RequestBody request: SetupRequest,
    ): UserView =
        users
            .get(setup.complete(request.setupToken, request.username, request.email, request.password).id)
            .toView(linkedPlayerName = null)
            .also { notes.target(it.id) }
}
