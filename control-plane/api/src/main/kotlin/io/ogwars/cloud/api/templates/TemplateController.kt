package io.ogwars.cloud.api.templates

import io.ogwars.cloud.api.audit.AuditNotes
import io.ogwars.cloud.api.audit.CurrentActor
import io.ogwars.cloud.api.audit.NotAudited
import io.ogwars.cloud.api.web.Anonymous
import io.ogwars.cloud.api.web.ApiArea
import io.ogwars.cloud.api.web.DownloadFailedException
import io.ogwars.cloud.api.web.Requires
import io.ogwars.cloud.api.web.Ticket
import io.ogwars.cloud.api.web.Tickets
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.store.OneTimeKind
import io.ogwars.cloud.domain.template.TemplateSource
import io.ogwars.cloud.domain.template.TemplateVersion
import io.ogwars.cloud.domain.user.ApiPermission
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.apache.catalina.connector.ClientAbortException
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.security.access.AccessDeniedException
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
import java.time.Instant
import java.util.UUID
import io.swagger.v3.oas.annotations.parameters.RequestBody as ApiRequestBody

data class TemplateVersionView(
    val id: UUID,
    /** Of the archive, or of the list of its parts when a server saved it. */
    val sha256: String,
    /** The archive's size, or that of the files a server saved. */
    val sizeBytes: Long,
    /** `BACKGROUND` is a STATIC server's save nobody asked for, while it ran or after a crash; only the newest is kept. */
    val source: TemplateSource,
    /** e.g. `user:0192…` or `system:template-agent` */
    val createdBy: String,
    val createdAt: Instant,
    /** New servers of the group start from this version. */
    val active: Boolean,
)

data class PromoteRequest(
    val versionId: UUID,
)

private fun TemplateVersion.toView(activeId: UUID?) =
    TemplateVersionView(id, sha256, sizeBytes, source, createdBy.toString(), createdAt, id == activeId)

@Tag(name = ApiArea.TEMPLATES)
@RestController
@RequestMapping("/api/v1/groups/{groupId}/templates")
class TemplateController(
    private val templates: Templates,
    private val tickets: Tickets,
    private val actors: CurrentActor,
    private val notes: AuditNotes,
) {
    @Operation(summary = "List a group's template versions")
    @Requires(ApiPermission.TEMPLATES_READ)
    @GetMapping
    fun list(
        @PathVariable groupId: String,
    ): List<TemplateVersionView> {
        val (group, versions) = templates.list(GroupId(groupId))
        return versions.map { it.toView(group.activeTemplateVersionId) }
    }

    @Operation(
        summary = "Upload a template",
        description = "The body is the `.tar.gz` itself. $STATIC_ACTIVATES_FOR_NOW",
    )
    @Requires(ApiPermission.TEMPLATES_WRITE)
    @PostMapping(consumes = [GZIP])
    @ResponseStatus(HttpStatus.CREATED)
    @ApiRequestBody(content = [Content(mediaType = GZIP, schema = Schema(type = "string", format = "binary"))])
    fun upload(
        @PathVariable groupId: String,
        request: HttpServletRequest,
    ): TemplateVersionView {
        val group = GroupId(groupId)
        val version = templates.upload(actors.current(), group, request.inputStream, request.contentLengthLong)
        notes.details(mapOf(VERSION_ID to version.id.toString()))
        return version.toView(templates.list(group).first.activeTemplateVersionId)
    }

    @Operation(summary = "Download a template version", description = "The answer is the `.tar.gz` itself.")
    @AnswersArchive
    @Requires(ApiPermission.TEMPLATES_READ)
    @GetMapping("/{versionId}/content", produces = [GZIP])
    fun download(
        @PathVariable groupId: String,
        @PathVariable versionId: UUID,
        response: HttpServletResponse,
    ) = templates.send(templates.version(GroupId(groupId), versionId), response)

    /** Lets a browser download the archive by itself through `/api/v1/template-downloads`, once and within 30 seconds. */
    @Operation(
        summary = "Get a ticket for a download without a token",
        description = "It works once and within 30 seconds, at `/api/v1/template-downloads`.",
    )
    @Requires(ApiPermission.TEMPLATES_READ)
    @NotAudited
    @PostMapping("/{versionId}/download-ticket")
    fun downloadTicket(
        @PathVariable groupId: String,
        @PathVariable versionId: UUID,
    ): Ticket =
        tickets.issue(OneTimeKind.TEMPLATE_DOWNLOAD, templates.version(GroupId(groupId), versionId).id.toString())

    /** Promotes a version, or rolls back to an older one (D-0042). */
    @Operation(summary = "Make a template version the active one")
    @Requires(ApiPermission.TEMPLATES_WRITE)
    @PutMapping("/active")
    fun promote(
        @PathVariable groupId: String,
        @RequestBody request: PromoteRequest,
    ): TemplateVersionView {
        notes.details(mapOf(VERSION_ID to request.versionId.toString()))
        return templates.promote(actors.current(), GroupId(groupId), request.versionId).toView(request.versionId)
    }

    @Operation(summary = "Delete a template version", description = "The active one cannot be deleted.")
    @Requires(ApiPermission.TEMPLATES_WRITE)
    @DeleteMapping("/{versionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(
        @PathVariable groupId: String,
        @PathVariable versionId: UUID,
    ) = templates.delete(GroupId(groupId), versionId)
}

/** Downloads a browser starts by itself; it sends no headers, so the ticket is its permission (D-0331). */
@Tag(name = ApiArea.TEMPLATES)
@RestController
@RequestMapping("/api/v1/template-downloads")
class TemplateDownloadController(
    private val templates: Templates,
    private val tickets: Tickets,
) {
    @Operation(
        summary = "Download a template version with a ticket",
        description = "The answer is the `.tar.gz` itself. Another call gives the ticket.",
    )
    @AnswersArchive
    @Anonymous
    @GetMapping(produces = [GZIP])
    fun get(
        @RequestParam ticket: String,
        response: HttpServletResponse,
    ) {
        val versionId =
            tickets.redeem(OneTimeKind.TEMPLATE_DOWNLOAD, ticket)
                ?: throw AccessDeniedException("The ticket was used or has expired")
        templates.send(templates.version(UUID.fromString(versionId)), response)
    }
}

private const val GZIP = "application/gzip"

@Target(AnnotationTarget.FUNCTION)
@ApiResponse(
    responseCode = "200",
    description = "The archive",
    content = [Content(mediaType = GZIP, schema = Schema(type = "string", format = "binary"))],
)
internal annotation class AnswersArchive

/** What the contract says about everything that gives a group a new version (D-0042). */
const val STATIC_ACTIVATES = "A static group activates it at once."

/** And about what comes from outside, which a running server overwrites like everything else (D-0123). */
internal const val STATIC_ACTIVATES_FOR_NOW =
    "A static group activates it at once, but the next save of a running server replaces it."

private fun Templates.send(
    version: TemplateVersion,
    response: HttpServletResponse,
) {
    response.contentType = GZIP
    // With the size the browser shows how far the download is; an archive still to be made has none yet.
    if (!version.isInParts) response.setContentLengthLong(version.sizeBytes)
    response.setHeader(
        HttpHeaders.CONTENT_DISPOSITION,
        "attachment; filename=\"${version.groupId}-${version.id}.tar.gz\"",
    )
    try {
        download(version, response.outputStream)
    } catch (_: ClientAbortException) {
        // Whoever downloaded it went away, so there is nobody to tell.
    } catch (e: Exception) {
        // What is announced as a file, a browser would save, the error in it too.
        if (!response.isCommitted) response.reset()
        throw DownloadFailedException("Template version ${version.id} could not be sent", e)
    }
}

/** A template version in an audit entry whose target is the group. */
internal const val VERSION_ID = "versionId"
