package io.ogwars.cloud.api.web

import org.springframework.http.HttpStatus

/** A failure whose answer has a [status] of its own; [ApiErrors] turns it into a problem detail. */
abstract class ApiException(
    val status: HttpStatus,
    message: String,
) : RuntimeException(message)

/** Refused for a reason with a [code] of its own, one of the node errors, which whoever asked in game reads. */
class RefusedException(
    status: HttpStatus,
    val code: String,
    message: String,
) : ApiException(status, message)

/** A file could not be sent, or not to its end. */
class DownloadFailedException(
    message: String,
    cause: Exception,
) : RuntimeException(message, cause)
