package io.ogwars.cloud.api.cases

import io.ogwars.cloud.api.audit.AuditNotes
import io.ogwars.cloud.api.audit.CurrentActor
import io.ogwars.cloud.api.audit.NotAudited
import io.ogwars.cloud.api.punishments.ModeratorView
import io.ogwars.cloud.api.punishments.toView
import io.ogwars.cloud.api.web.Anonymous
import io.ogwars.cloud.api.web.ApiArea
import io.ogwars.cloud.api.web.Requires
import io.ogwars.cloud.api.web.Ticket
import io.ogwars.cloud.api.web.Tickets
import io.ogwars.cloud.api.web.sendFile
import io.ogwars.cloud.domain.moderation.CaseFile
import io.ogwars.cloud.domain.moderation.CaseFileType
import io.ogwars.cloud.domain.store.OneTimeKind
import io.ogwars.cloud.domain.user.ApiPermission
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.ContentDisposition
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpRange
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.access.AccessDeniedException
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.Duration
import java.time.Instant
import java.util.UUID
import io.swagger.v3.oas.annotations.parameters.RequestBody as ApiRequestBody

data class CaseFileView(
    val id: UUID,
    val name: String,
    /** What it is, as its content says. */
    val type: CaseFileType,
    val sizeBytes: Long,
    val addedBy: ModeratorView,
    val addedAt: Instant,
)

fun CaseFile.toView() = CaseFileView(id, name, type, sizeBytes, addedBy.toView(), addedAt)

/** What a case takes. */
data class CaseFileLimits(
    val maxSizeBytes: Long,
    val maxFiles: Int,
)

@Tag(name = ApiArea.MODERATION)
@RestController
@RequestMapping(CASES_PATH)
class CaseFileController(
    private val files: CaseFiles,
    private val cases: Cases,
    private val workers: CaseWorkers,
    private val tickets: Tickets,
    private val actors: CurrentActor,
    private val notes: AuditNotes,
) {
    @Operation(
        summary = "Add a picture or a video to a case",
        description = "The body is the file itself: PNG, JPEG, WebP, MP4 or WebM, whatever its name says.",
    )
    @Requires(ApiPermission.MODERATION_WRITE)
    @PostMapping("/{id}/files", consumes = [MediaType.APPLICATION_OCTET_STREAM_VALUE])
    @ResponseStatus(HttpStatus.CREATED)
    @ApiRequestBody(
        content = [
            Content(
                mediaType = MediaType.APPLICATION_OCTET_STREAM_VALUE,
                schema = Schema(type = "string", format = "binary"),
            ),
        ],
    )
    fun addFile(
        @PathVariable id: UUID,
        @Parameter(schema = Schema(minLength = 1, maxLength = CaseFile.MAX_NAME_LENGTH))
        @RequestParam name: String,
        request: HttpServletRequest,
    ): CaseFileView {
        val file = files.add(caller(), id, name, request.inputStream, request.contentLengthLong)
        notes.details(mapOf(FILE to file.id.toString()))
        return file.toView()
    }

    @Operation(
        summary = "Get a ticket for a case's files",
        description = "It opens each of them at `/api/v1/case-files/{id}`, for an hour.",
    )
    @Requires(ApiPermission.MODERATION_READ)
    @NotAudited
    @PostMapping("/{id}/files/view-ticket")
    fun fileTicket(
        @PathVariable id: UUID,
    ): Ticket = tickets.issue(OneTimeKind.CASE_FILES, cases.get(caller().holder, id).id.toString(), TICKET_LIFETIME)

    @Operation(summary = "Delete a file of a case", description = ONLY_ONES_OWN)
    @Requires(ApiPermission.MODERATION_WRITE)
    @DeleteMapping("/{id}/files/{file}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun deleteFile(
        @PathVariable id: UUID,
        @PathVariable file: UUID,
    ) {
        notes.details(mapOf(FILE to file.toString()))
        files.delete(caller(), id, file)
    }

    private fun caller() = workers.caller(actors.current())

    private companion object {
        /** In an audit entry whose target is the case. */
        const val FILE = "file"

        /** Long enough to watch a video, which a browser asks for in pieces. */
        val TICKET_LIFETIME: Duration = Duration.ofHours(1)
    }
}

/** Where pages take pictures and videos from; a browser sends no headers for those, so the ticket is its permission. */
@Tag(name = ApiArea.MODERATION)
@RestController
@RequestMapping("/api/v1/case-files")
class CaseFileViewController(
    private val files: CaseFiles,
    private val tickets: Tickets,
) {
    @Operation(
        summary = "Look at a file of a case with a ticket",
        description = "The answer is the picture or the video itself, or the part a `Range` header asks for.",
    )
    @ApiResponse(
        responseCode = "200",
        description = "The file, as the type its content has",
        content = [
            Content(
                mediaType = MediaType.APPLICATION_OCTET_STREAM_VALUE,
                schema = Schema(type = "string", format = "binary"),
            ),
        ],
    )
    @Anonymous
    @GetMapping("/{id}")
    fun get(
        @PathVariable id: UUID,
        @RequestParam ticket: String,
        @Parameter(hidden = true)
        @RequestHeader(HttpHeaders.RANGE, required = false)
        range: String?,
        response: HttpServletResponse,
    ) {
        val caseId =
            tickets.read(OneTimeKind.CASE_FILES, ticket) ?: throw AccessDeniedException("The ticket has expired")
        val file = files.get(UUID.fromString(caseId), id)
        response.setHeader(HttpHeaders.ACCEPT_RANGES, "bytes")
        val part = if (range == null) null else partOf(range, file.sizeBytes)
        if (range != null && part == null) {
            response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes */${file.sizeBytes}")
            response.status = HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE.value()
            return
        }
        response.contentType = file.type.mediaType
        // A stranger's file must not run anything, wherever a browser opens it.
        response.setHeader("Content-Security-Policy", "default-src 'none'; sandbox")
        response.setHeader(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition
                .inline()
                .filename(file.name, Charsets.UTF_8)
                .build()
                .toString(),
        )
        if (part != null) {
            response.status = HttpStatus.PARTIAL_CONTENT.value()
            response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes ${part.first}-${part.last}/${file.sizeBytes}")
        }
        response.setContentLengthLong(part?.run { last - first + 1 } ?: file.sizeBytes)
        response.sendFile("File $id") { files.download(file, it, part) }
    }

    /** The first part [range] asks for, which is all that players of videos do; null when the file has nothing there. */
    private fun partOf(
        range: String,
        size: Long,
    ): LongRange? {
        val asked =
            try {
                HttpRange.parseRanges(range).firstOrNull()
            } catch (_: IllegalArgumentException) {
                null
            } ?: return null
        val part = asked.getRangeStart(size)..asked.getRangeEnd(size)
        return part.takeIf { it.first < size && !it.isEmpty() }
    }
}
