package io.ogwars.cloud.api.web

import jakarta.servlet.http.HttpServletRequest
import org.springframework.boot.autoconfigure.web.WebProperties
import org.springframework.boot.webmvc.autoconfigure.error.BasicErrorController
import org.springframework.boot.webmvc.autoconfigure.error.ErrorViewResolver
import org.springframework.boot.webmvc.error.ErrorAttributes
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller

/**
 * Failures no handler answered, a filter's included, as problem details like every other, which the client's ApiError
 * relies on (D-0189). A browser that asks for a page keeps Spring's.
 */
@Controller
class ProblemErrorController(
    attributes: ErrorAttributes,
    web: WebProperties,
    views: List<ErrorViewResolver>,
) : BasicErrorController(attributes, web.error, views) {
    override fun error(request: HttpServletRequest): ResponseEntity<Map<String, Any?>> {
        val status = getStatus(request)
        return ResponseEntity
            .status(status)
            .contentType(MediaType.APPLICATION_PROBLEM_JSON)
            .body(mapOf("status" to status.value(), "title" to status.reasonPhrase))
    }
}
