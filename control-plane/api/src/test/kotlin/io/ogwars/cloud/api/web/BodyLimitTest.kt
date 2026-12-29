package io.ogwars.cloud.api.web

import io.ogwars.cloud.apitest.ApiTest
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import jakarta.servlet.http.HttpServletRequestWrapper
import org.junit.jupiter.api.Test
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpRequest.BodyPublisher
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse
import java.util.UUID

/** Anyone may send these requests, so what they send must not fill the API's memory. */
@ApiTest
class BodyLimitTest(
    @LocalServerPort private val port: Int,
) {
    private val http = HttpClient.newHttpClient()
    private val large = """{"token":"${"x".repeat(BodyLimitFilter.LIMIT.toBytes().toInt())}"}""".toByteArray()

    @Test
    fun `a body above the limit is refused, whether it says its size or not`() {
        listOf("/api/v1/setup", "/webauthn/register/options", "/login/webauthn").forEach { path ->
            send(path, BodyPublishers.ofByteArray(large)) shouldBe CONTENT_TOO_LARGE
        }
        send("/api/v1/setup", unsized(large)) shouldBe CONTENT_TOO_LARGE
    }

    // As Spring Security's passkey filters do, which no advice covers.
    @Test
    fun `a filter that reads too much gets the same answer`() {
        val request = MockHttpServletRequest("POST", "/login/webauthn").apply { setContent(large) }
        val unsized =
            object : HttpServletRequestWrapper(request) {
                override fun getContentLengthLong() = -1L
            }
        val response = MockHttpServletResponse()

        BodyLimitFilter().doFilter(unsized, response) { read, _ ->
            try {
                read.inputStream.readAllBytes()
            } catch (e: IOException) {
                throw IllegalStateException("could not read", e)
            }
        }

        response.status shouldBe CONTENT_TOO_LARGE
    }

    @Test
    fun `uploads have limits of their own`() {
        listOf(
            "groups/bedwars/templates",
            "groups/bedwars/templates/imports",
            "groups/bedwars/templates/imports/server-pack",
            "cases/${UUID.randomUUID()}/files",
        ).forEach { path ->
            val request = MockHttpServletRequest("POST", "/api/v1/$path").apply { setContent(large) }
            var read = 0

            BodyLimitFilter().doFilter(request, MockHttpServletResponse()) { passed, _ ->
                read = passed.inputStream.readAllBytes().size
            }

            withClue(path) { read shouldBe large.size }
        }
    }

    @Test
    fun `a body below it is read`() {
        send("/api/v1/setup", unsized("""{"token":"wrong"}""".toByteArray())) shouldBe BAD_REQUEST
    }

    private fun unsized(body: ByteArray) = BodyPublishers.ofInputStream { ByteArrayInputStream(body) }

    private fun send(
        path: String,
        body: BodyPublisher,
    ): Int =
        http
            .send(
                HttpRequest
                    .newBuilder(URI("http://localhost:$port$path"))
                    .version(HttpClient.Version.HTTP_1_1)
                    .header("Content-Type", "application/json")
                    .POST(body)
                    .build(),
                HttpResponse.BodyHandlers.discarding(),
            ).statusCode()

    private companion object {
        const val BAD_REQUEST = 400
        const val CONTENT_TOO_LARGE = 413
    }
}
