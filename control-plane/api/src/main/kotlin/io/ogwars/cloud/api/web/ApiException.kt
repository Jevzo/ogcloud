package io.ogwars.cloud.api.web

import org.springframework.http.HttpStatus

/** A failure whose answer has a [status] of its own; [ApiErrors] turns it into a problem detail. */
abstract class ApiException(
    val status: HttpStatus,
    message: String,
) : RuntimeException(message)

/** A file could not be sent, or not to its end. */
class DownloadFailedException(
    message: String,
    cause: Exception,
) : RuntimeException(message, cause)
