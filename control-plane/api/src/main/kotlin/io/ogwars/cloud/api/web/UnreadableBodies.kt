package io.ogwars.cloud.api.web

import org.springframework.core.annotation.Order
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import tools.jackson.core.JacksonException
import tools.jackson.core.exc.InputCoercionException
import tools.jackson.core.exc.StreamReadException
import tools.jackson.databind.DatabindException
import tools.jackson.databind.exc.InvalidFormatException
import tools.jackson.databind.exc.InvalidNullException
import tools.jackson.databind.exc.MismatchedInputException

/** Says what is wrong with a request's body and where; Spring's own answer, whose advice has order 0, does not. */
@RestControllerAdvice
@Order(-1)
class UnreadableBodies {
    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun unreadable(e: HttpMessageNotReadableException): ProblemDetail =
        ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, explained(e.cause))

    private fun explained(cause: Throwable?): String =
        when (cause) {
            null -> "The request needs a body"

            is InputCoercionException -> "${fieldOf(cause)} is out of range"

            is StreamReadException -> "The body is not valid JSON at line ${cause.location.lineNr}"

            is InvalidNullException -> "${fieldOf(cause)} is required"

            is InvalidFormatException -> "${fieldOf(cause)} ${expected(cause.targetType)}"

            // Jackson tells a missing number from one of another type in its message only.
            is MismatchedInputException -> "${fieldOf(cause)} is missing or has the wrong type"

            // A value class or a constructor refused it, and says why.
            is DatabindException -> "${fieldOf(cause)}: ${cause.cause?.message ?: WRONG_FORMAT}"

            else -> "The body cannot be read"
        }

    private fun expected(type: Class<*>?): String =
        type?.enumConstants?.joinToString(prefix = "must be one of ") { (it as Enum<*>).name } ?: WRONG_FORMAT

    /** Such as `settings.scaling.minOnline` or `permissions[2]`. */
    private fun fieldOf(e: JacksonException): String =
        e.path
            .joinToString("") { step -> step.propertyName?.let { ".$it" } ?: "[${step.index}]" }
            .removePrefix(".")
            .ifEmpty { "The body" }

    private companion object {
        const val WRONG_FORMAT = "has the wrong type or format"
    }
}
