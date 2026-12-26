package io.ogwars.cloud.api.web

import org.springframework.http.HttpStatus

/** A failure whose answer has a [status] of its own; [ApiErrors] turns it into a problem detail. */
abstract class ApiException(
    val status: HttpStatus,
    message: String,
) : RuntimeException(message)
