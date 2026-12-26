package io.ogwars.cloud.api.auth

import io.ogwars.cloud.api.web.retryAfterSeconds
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.bind.annotation.RestControllerAdvice

/** What only Spring Security's exceptions can say, which the sign-in needs, so they are no `ApiException`. */
@RestControllerAdvice(annotations = [RestController::class])
class SignInErrors {
    /** Too many wrong passwords or codes at the account in a row (D-0293). */
    @ExceptionHandler(HeldBackException::class)
    fun heldBack(e: HeldBackException): ResponseEntity<ProblemDetail> =
        ResponseEntity
            .status(HttpStatus.TOO_MANY_REQUESTS)
            .header(HttpHeaders.RETRY_AFTER, e.retryAfter.retryAfterSeconds().toString())
            .body(ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, e.message))
}
