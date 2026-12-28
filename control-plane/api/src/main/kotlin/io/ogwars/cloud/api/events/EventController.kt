package io.ogwars.cloud.api.events

import io.ogwars.cloud.api.audit.CurrentActor
import io.ogwars.cloud.api.audit.NotAudited
import io.ogwars.cloud.api.web.Anonymous
import io.ogwars.cloud.api.web.AnyCaller
import io.ogwars.cloud.api.web.ApiArea
import io.ogwars.cloud.api.web.Ticket
import io.ogwars.cloud.api.web.callerPermissions
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.MediaType
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter

/** Live updates over Server-Sent Events (D-0018, D-0105). */
@Tag(name = ApiArea.EVENTS)
@RestController
@RequestMapping("/api/v1/events")
class EventController(
    private val tickets: EventTickets,
    private val events: LiveEvents,
    private val actors: CurrentActor,
) {
    /**
     * A single-use ticket for the stream, valid 30 seconds, carrying the caller's permissions. The stream ends with the
     * access token, after 5 minutes at most.
     */
    @Operation(summary = "Get a ticket for the event stream", description = "It works once and within 30 seconds.")
    @AnyCaller
    @NotAudited
    @PostMapping("/tickets")
    fun ticket(
        @AuthenticationPrincipal token: Jwt,
    ): Ticket =
        tickets.issue(
            actors.current(),
            callerPermissions(),
            checkNotNull(token.expiresAt) { "An access token without an end was accepted" },
        )

    /** Events `server`, `job`, `scaling`, `alert` and `case`, each only with the permission it needs; at-most-once. */
    @Operation(
        summary = "Listen to what happens",
        description =
            "Server-Sent Events. `/api/v1/events/tickets` gives the ticket. An event's name, `server`, `job`, " +
                "`scaling`, `alert` or `case`, tells which of these its data is. Each kind needs its permission, and " +
                "the stream ends with the access token.",
    )
    @Anonymous
    @GetMapping(produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
    @ApiResponse(
        responseCode = "200",
        description = "The event name tells which schema its data has",
        content = [
            Content(
                mediaType = MediaType.TEXT_EVENT_STREAM_VALUE,
                schema =
                    Schema(
                        oneOf = [
                            ServerEvent::class, JobEvent::class, ScalingEvent::class, AlertEvent::class,
                            CaseEvent::class,
                        ],
                    ),
            ),
        ],
    )
    fun stream(
        @RequestParam ticket: String,
    ): SseEmitter {
        val grant = tickets.redeem(ticket) ?: throw AccessDeniedException("The ticket was used or has expired")
        return events.subscribe(grant)
    }
}
