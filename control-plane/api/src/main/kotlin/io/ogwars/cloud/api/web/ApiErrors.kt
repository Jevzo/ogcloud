package io.ogwars.cloud.api.web

import io.ogwars.cloud.domain.store.ConflictException
import io.ogwars.cloud.domain.store.StaleUpdateException
import io.ogwars.cloud.domain.text.InvalidTextException
import io.ogwars.cloud.messaging.PublishException
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.security.access.AccessDeniedException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.bind.annotation.RestControllerAdvice
import java.security.Principal
import java.sql.SQLException

/**
 * Domain failures of the REST API as RFC 9457 problem details; everything else, the HTML login pages included,
 * keeps Spring's own mapping.
 */
@RestControllerAdvice(annotations = [RestController::class])
class ApiErrors {
    private val log = LoggerFactory.getLogger(javaClass)

    @ExceptionHandler(NoSuchElementException::class)
    fun notFound(e: NoSuchElementException): ProblemDetail = problem(HttpStatus.NOT_FOUND, e)

    @ExceptionHandler(IllegalArgumentException::class)
    fun badRequest(e: IllegalArgumentException): ProblemDetail = problem(HttpStatus.BAD_REQUEST, e)

    /** In-game texts a field may not hold, each error coded so the dashboard can show it at its place (D-0205). */
    @ExceptionHandler(InvalidTextException::class)
    fun invalidText(e: InvalidTextException): ProblemDetail =
        problem(HttpStatus.BAD_REQUEST, e).apply {
            setProperty(TEXT_ERRORS, e.errors.mapValues { (_, errors) -> errors.map(TextErrorView::of) })
        }

    /** Someone changed the record since the caller read it (D-0069): reload and retry. */
    @ExceptionHandler(StaleUpdateException::class)
    fun stale(e: StaleUpdateException): ProblemDetail = problem(HttpStatus.CONFLICT, e)

    /** The change contradicts current state, e.g. it would remove the last owner. */
    @ExceptionHandler(ConflictException::class)
    fun conflict(e: ConflictException): ProblemDetail = problem(HttpStatus.CONFLICT, e)

    /** Somebody else's change came between the caller's checks and the write. */
    @ExceptionHandler(DataIntegrityViolationException::class)
    fun contradicted(e: DataIntegrityViolationException): ProblemDetail {
        log.warn("The database refused a change", e)
        // Class 22: a value no column can hold, however often the caller tries.
        if ((e.mostSpecificCause as? SQLException)?.sqlState?.startsWith(DATA_EXCEPTION) == true) {
            return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "A value cannot be stored")
        }
        return ProblemDetail.forStatusAndDetail(
            HttpStatus.CONFLICT,
            "Something this change depends on has changed meanwhile; reload and try again",
        )
    }

    @ExceptionHandler(ApiException::class)
    fun withStatus(e: ApiException): ProblemDetail = problem(e.status, e)

    /** A command could not be handed to Kafka; nothing was saved, so retrying is safe. */
    @ExceptionHandler(PublishException::class)
    fun unavailable(e: PublishException): ProblemDetail = problem(HttpStatus.SERVICE_UNAVAILABLE, e)

    /**
     * Stays unanswered, whatever caused it. So the server cuts the connection of a caller who has part of the file, and
     * nobody takes that part for the whole one.
     */
    @ExceptionHandler(DownloadFailedException::class)
    fun downloadFailed(e: DownloadFailedException): ProblemDetail = throw e

    /** Says why; Spring Security's own answer is empty. It still asks a caller without a token for one. */
    @ExceptionHandler(AccessDeniedException::class)
    fun forbidden(
        e: AccessDeniedException,
        caller: Principal?,
    ): ProblemDetail = if (caller == null) throw e else problem(HttpStatus.FORBIDDEN, e)

    private companion object {
        const val TEXT_ERRORS = "textErrors"
        const val DATA_EXCEPTION = "22"
    }

    private fun problem(
        status: HttpStatus,
        e: Exception,
    ): ProblemDetail = ProblemDetail.forStatusAndDetail(status, e.message ?: status.reasonPhrase)
}
