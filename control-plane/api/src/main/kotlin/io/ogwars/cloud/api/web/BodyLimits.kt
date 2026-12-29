package io.ogwars.cloud.api.web

import jakarta.servlet.FilterChain
import jakarta.servlet.ReadListener
import jakarta.servlet.ServletInputStream
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import jakarta.servlet.http.HttpServletResponse
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterProperties
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ProblemDetail
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import org.springframework.security.web.util.matcher.OrRequestMatcher
import org.springframework.security.web.util.matcher.RequestMatcher
import org.springframework.util.unit.DataSize
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.filter.OncePerRequestFilter
import java.io.BufferedReader

/**
 * Answers 413 to a request body above [LIMIT]. JSON is read into memory whole, on endpoints open to anyone too, so
 * without a limit a few requests fill the heap. Uploads are streamed and have a limit of their own.
 */
class BodyLimitFilter : OncePerRequestFilter() {
    override fun shouldNotFilter(request: HttpServletRequest): Boolean = UPLOADS.matches(request)

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        if (request.contentLengthLong > LIMIT.toBytes()) {
            refuse(response)
            return
        }
        val limited = LimitedRequest(request)
        try {
            chain.doFilter(limited, response)
        } catch (e: Exception) {
            // Spring Security's own JSON endpoints throw what reading threw, wrapped or not.
            if (!limited.exceeded || response.isCommitted) throw e
            refuse(response)
        }
    }

    private fun refuse(response: HttpServletResponse) {
        response.status = HttpStatus.CONTENT_TOO_LARGE.value()
        response.contentType = MediaType.APPLICATION_PROBLEM_JSON_VALUE
        response.writer.write(
            """{"status":413,"title":"Content Too Large","detail":"${BodyTooLargeException(LIMIT).message}"}""",
        )
    }

    private class LimitedRequest(
        request: HttpServletRequest,
    ) : HttpServletRequestWrapper(request) {
        private val body by lazy { LimitedBody(super.getInputStream()) }

        /** Set only by a body that was read, so asking does not open one. */
        var exceeded = false
            private set

        override fun getInputStream(): ServletInputStream = body

        override fun getReader(): BufferedReader =
            body.bufferedReader(characterEncoding?.let { charset(it) } ?: Charsets.UTF_8)

        private inner class LimitedBody(
            private val source: ServletInputStream,
        ) : ServletInputStream() {
            private val counted = BoundedInputStream(source, LIMIT)

            override fun read(): Int = counting { counted.read() }

            override fun read(
                buffer: ByteArray,
                offset: Int,
                length: Int,
            ): Int = counting { counted.read(buffer, offset, length) }

            override fun isFinished(): Boolean = source.isFinished

            override fun isReady(): Boolean = source.isReady

            override fun setReadListener(listener: ReadListener) = source.setReadListener(listener)

            override fun close() = source.close()

            private fun counting(read: () -> Int): Int =
                try {
                    read()
                } finally {
                    exceeded = counted.exceeded
                }
        }
    }

    companion object {
        /** The largest body is the network settings', whose texts and icon stay below 100 kB. */
        val LIMIT: DataSize = DataSize.ofMegabytes(1)

        private val UPLOADS: RequestMatcher =
            PathPatternRequestMatcher.withDefaults().let { paths ->
                OrRequestMatcher(
                    listOf(
                        "/groups/{groupId}/templates",
                        "/groups/{groupId}/templates/imports",
                        "/groups/{groupId}/templates/imports/server-pack",
                        "/cases/{id}/files",
                    ).map { paths.matcher(HttpMethod.POST, "/api/v1$it") },
                )
            }
    }
}

/** Finds the cause of an unreadable body before [UnreadableBodies] answers 400 to it. */
@RestControllerAdvice
@Order(-2)
class BodyLimitErrors {
    @ExceptionHandler(BodyTooLargeException::class)
    fun tooLarge(e: BodyTooLargeException): ProblemDetail =
        ProblemDetail.forStatusAndDetail(HttpStatus.CONTENT_TOO_LARGE, e.message)
}

@Configuration(proxyBeanMethods = false)
class BodyLimitConfiguration {
    /** Ahead of Spring Security, whose passkey endpoints read JSON themselves. */
    @Bean
    fun bodyLimitFilter(): FilterRegistrationBean<BodyLimitFilter> =
        FilterRegistrationBean(BodyLimitFilter()).apply { order = SecurityFilterProperties.DEFAULT_FILTER_ORDER - 1 }
}
