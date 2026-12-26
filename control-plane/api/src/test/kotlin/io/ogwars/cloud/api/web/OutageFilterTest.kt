package io.ogwars.cloud.api.web

import io.ogwars.cloud.domain.common.OutageDetector
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import jakarta.servlet.ServletException
import jakarta.servlet.http.HttpServlet
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import java.net.ConnectException

class OutageFilterTest {
    private val response = MockHttpServletResponse()
    private val filter = OutageFilter(listOf(OutageDetector { it is ConnectException }))

    @Test
    fun `a store that is away makes callers try again later`() {
        response.addHeader("X-Half", "written")

        answerWith(ServletException(IllegalStateException(ConnectException("Valkey"))))

        response.status shouldBe 503
        response.getHeader("Retry-After") shouldBe "10"
        response.contentType shouldBe "application/problem+json"
        response.getHeader("X-Half") shouldBe null
    }

    @Test
    fun `any other failure stays what it is`() {
        shouldThrow<IllegalStateException> { answerWith(IllegalStateException("A bug")) }
    }

    @Test
    fun `an answer already on its way is not replaced`() {
        response.isCommitted = true

        shouldThrow<ConnectException> { answerWith(ConnectException("Valkey")) }
    }

    private fun answerWith(failure: Exception) =
        filter.doFilter(
            MockHttpServletRequest("GET", "/login"),
            response,
            MockFilterChain(
                object : HttpServlet() {
                    override fun service(
                        request: HttpServletRequest,
                        response: HttpServletResponse,
                    ) = throw failure
                },
            ),
        )
}
