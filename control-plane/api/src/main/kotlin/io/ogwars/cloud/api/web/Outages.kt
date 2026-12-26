package io.ogwars.cloud.api.web

import io.ogwars.cloud.domain.common.OutageDetector
import io.ogwars.cloud.domain.common.isOutage
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.session.web.http.SessionRepositoryFilter
import org.springframework.web.filter.OncePerRequestFilter

/** Answers 503 while Valkey or PostgreSQL is away, so that callers know to try again (D-0330). */
class OutageFilter(
    private val dependencies: List<OutageDetector>,
) : OncePerRequestFilter() {
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        try {
            chain.doFilter(request, response)
        } catch (e: Exception) {
            if (response.isCommitted || !dependencies.isOutage(e)) throw e
            logger.warn("${request.method} ${request.requestURI}: a dependency is away: ${rootOf(e)}")
            response.reset()
            response.status = HttpStatus.SERVICE_UNAVAILABLE.value()
            response.setHeader(HttpHeaders.RETRY_AFTER, RETRY_AFTER_SECONDS)
            response.contentType = MediaType.APPLICATION_PROBLEM_JSON_VALUE
            response.writer.write(
                """{"status":503,"title":"Service Unavailable","detail":"OgCloud cannot reach its data right now."}""",
            )
        }
    }

    private fun rootOf(e: Throwable): Throwable = generateSequence(e) { it.cause }.take(MAX_CAUSES).last()

    companion object {
        private const val MAX_CAUSES = 20

        /** About as long as a new primary takes. */
        const val RETRY_AFTER_SECONDS = "10"
    }
}

@Configuration(proxyBeanMethods = false)
class OutageConfiguration {
    /** Around everything that asks a store: the login sessions, the rate limits, Spring Security and the handlers. */
    @Bean
    fun outageFilter(dependencies: List<OutageDetector>): FilterRegistrationBean<OutageFilter> =
        FilterRegistrationBean(OutageFilter(dependencies)).apply { order = SessionRepositoryFilter.DEFAULT_ORDER - 1 }
}
