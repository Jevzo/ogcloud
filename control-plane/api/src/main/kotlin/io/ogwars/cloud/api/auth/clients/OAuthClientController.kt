package io.ogwars.cloud.api.auth.clients

import io.ogwars.cloud.api.audit.AuditNotes
import io.ogwars.cloud.api.audit.CurrentActor
import io.ogwars.cloud.api.web.ApiArea
import io.ogwars.cloud.api.web.OwnersOnly
import io.ogwars.cloud.api.web.Requires
import io.ogwars.cloud.domain.user.AccountNames
import io.ogwars.cloud.domain.user.ApiPermission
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

data class CreateOAuthClientRequest(
    @field:Schema(minLength = 1, maxLength = AccountNames.MAX_NAME)
    val name: String,
    val scopes: List<String>,
)

data class UpdateOAuthClientRequest(
    @field:Schema(minLength = 1, maxLength = AccountNames.MAX_NAME)
    val name: String,
    val scopes: List<String>,
    val version: Long,
)

@Tag(name = ApiArea.OAUTH_CLIENTS)
@RestController
@RequestMapping("/api/v1/oauth-clients")
class OAuthClientController(
    private val clients: OAuthClientManagement,
    private val actors: CurrentActor,
    private val notes: AuditNotes,
) {
    @Operation(summary = "List the OAuth clients")
    @Requires(ApiPermission.OAUTH_CLIENTS_READ)
    @GetMapping
    fun list(): List<OAuthClientView> = clients.list()

    @Operation(summary = "Create an OAuth client", description = "The secret is shown only here.")
    @OwnersOnly
    @Requires(ApiPermission.OAUTH_CLIENTS_WRITE)
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun create(
        @RequestBody request: CreateOAuthClientRequest,
    ): OAuthClientCredentials =
        clients.create(actors.current(), request.name, request.scopes).also {
            notes.target(it.clientId)
            notes.details(mapOf("scopes" to it.scopes.joinToString()))
        }

    @Operation(summary = "Change an OAuth client")
    @OwnersOnly
    @Requires(ApiPermission.OAUTH_CLIENTS_WRITE)
    @PutMapping("/{clientId}")
    fun update(
        @PathVariable clientId: String,
        @RequestBody request: UpdateOAuthClientRequest,
    ): OAuthClientView {
        val before = clients.get(clientId)
        return clients
            .update(actors.current(), clientId, request.version, request.name, request.scopes)
            .also { notes.changed(before, it) }
    }

    @Operation(summary = "Replace a client's secret", description = "The secret is shown only here.")
    @OwnersOnly
    @Requires(ApiPermission.OAUTH_CLIENTS_WRITE)
    @PostMapping("/{clientId}/secret")
    fun rotateSecret(
        @PathVariable clientId: String,
    ): OAuthClientCredentials = clients.rotateSecret(actors.current(), clientId)

    @Operation(summary = "Delete an OAuth client")
    @OwnersOnly
    @Requires(ApiPermission.OAUTH_CLIENTS_WRITE)
    @DeleteMapping("/{clientId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(
        @PathVariable clientId: String,
    ) = clients.delete(actors.current(), clientId)
}
