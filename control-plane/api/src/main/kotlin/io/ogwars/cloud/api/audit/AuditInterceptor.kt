package io.ogwars.cloud.api.audit

import io.ogwars.cloud.contracts.events.v1.EventMetadata
import io.ogwars.cloud.contracts.toInstant
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.audit.AuditEntry
import io.ogwars.cloud.domain.common.IdGenerator
import io.ogwars.cloud.domain.store.AuditLogStore
import io.ogwars.cloud.messaging.actor
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.stereotype.Component
import org.springframework.web.method.HandlerMethod
import org.springframework.web.servlet.HandlerInterceptor
import org.springframework.web.servlet.HandlerMapping
import java.time.Clock
import java.time.Instant
import java.util.UUID

/** Changes the interceptor must not record: nothing changed (a live-update ticket), or the service records it. */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class NotAudited

/** Who acts on the API; resolved from the access token. */
fun interface CurrentActor {
    fun current(): Actor
}

/** Appends audit entries; the interceptor records plain changes, services the entries it cannot (D-0107). */
@Component
class AuditTrail(
    private val audit: AuditLogStore,
    private val ids: IdGenerator,
    private val clock: Clock,
) {
    fun record(
        actor: Actor,
        action: String,
        targetType: String,
        targetId: String,
        details: Map<String, String> = emptyMap(),
    ) = append(ids.next(), clock.instant(), actor, action, targetType, targetId, details)

    /** Records what [event] tells, as of when it happened; its id is the entry's, so told twice it stands once. */
    fun record(
        event: EventMetadata,
        action: String,
        targetType: String,
        targetId: String,
        details: Map<String, String> = emptyMap(),
    ) = append(
        UUID.fromString(event.eventId),
        event.occurredAt.toInstant(),
        event.actor(),
        action,
        targetType,
        targetId,
        details,
    )

    private fun append(
        id: UUID,
        at: Instant,
        actor: Actor,
        action: String,
        targetType: String,
        targetId: String,
        details: Map<String, String>,
    ) {
        val held = details.mapValues { (_, text) -> storable(text) }
        audit.append(AuditEntry(id, at, actor, action, targetType, storable(targetId, MAX_TARGET), held))
    }

    // PostgreSQL refuses an entry whose text holds a NUL or half a character, as a cut can leave; none may get lost so.
    private fun storable(
        text: String,
        most: Int = MAX_DETAIL,
    ): String {
        val shown = if (text.length > most) text.take(most) + CUT else text
        return String(shown.replace(NUL, REPLACEMENT).toByteArray())
    }

    companion object {
        /** As long as a stored in-game text may be (D-0205). */
        const val MAX_DETAIL = 2_048

        /** Longer than any id; the index over targets takes no long text. */
        const val MAX_TARGET = 200
        private const val CUT = "\u2026"
        private const val NUL = '\u0000'
        private const val REPLACEMENT = '\uFFFD'
    }
}

/** Every successful change through the API lands in the audit log (D-0049 keeps it pseudonymisable). */
@Component
class AuditInterceptor(
    private val trail: AuditTrail,
    private val actors: CurrentActor,
) : HandlerInterceptor {
    override fun afterCompletion(
        request: HttpServletRequest,
        response: HttpServletResponse,
        handler: Any,
        ex: Exception?,
    ) {
        if (request.method !in CHANGING_METHODS || ex != null || response.status >= FIRST_ERROR_STATUS) return
        if (handler is HandlerMethod && handler.hasMethodAnnotation(NotAudited::class.java)) return
        val pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE) as? String ?: return

        @Suppress("UNCHECKED_CAST") // Spring stores the URI template variables as a String map.
        val typed =
            request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) as? Map<String, String> ?: emptyMap()
        val variables = typed.mapValues { (_, text) -> canonical(text) }
        // The first in the path: what belongs to a group or player names that one, so filtering by it finds this too.
        val named = variables.keys.minByOrNull { pattern.indexOf("{$it") }
        trail.record(
            actors.current(),
            "${request.method} $pattern",
            AuditNotes.typeOf(request) ?: pattern.removePrefix(API_PREFIX).trimStart('/').substringBefore('/'),
            AuditNotes.targetOf(request) ?: variables[named].orEmpty(),
            variables.filterKeys { it != named } + AuditNotes.detailsOf(request),
        )
    }

    /** An id as everything else writes it, whatever its capitals, so that the log is found and filtered by it. */
    private fun canonical(text: String): String =
        if (UUID_FORM.matches(text)) UUID.fromString(text).toString() else text

    private companion object {
        val UUID_FORM = Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")
        val CHANGING_METHODS = setOf("POST", "PUT", "PATCH", "DELETE")
        const val FIRST_ERROR_STATUS = 400
        const val API_PREFIX = "/api/v1"
    }
}
