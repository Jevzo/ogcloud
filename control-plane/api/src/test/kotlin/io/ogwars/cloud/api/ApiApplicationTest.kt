package io.ogwars.cloud.api

import io.ogwars.cloud.apitest.ApiTest
import io.ogwars.cloud.apitest.OAuthHttp
import io.ogwars.cloud.apitest.TestSigningKeys
import io.ogwars.cloud.persistence.SchemaVersionProbe
import io.ogwars.cloud.service.GoldenFiles
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.web.server.LocalManagementPort
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.core.env.Environment
import org.springframework.jdbc.core.simple.JdbcClient
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path

@ApiTest
class ApiApplicationTest(
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val schema: SchemaVersionProbe,
    @LocalServerPort private val port: Int,
    @LocalManagementPort private val managementPort: Int,
    @Autowired private val environment: Environment,
) {
    private val http = HttpClient.newHttpClient()
    private val oauth = OAuthHttp(port)
    private val management = OAuthHttp(managementPort)
    private val token =
        TestSigningKeys.accessToken(
            TestSigningKeys.key(TestSigningKeys.CURRENT),
            listOf("servers:read"),
        )

    @Test
    fun `the API migrates the schema and reports ready`() {
        schema.appliedVersion() shouldBe schema.requiredVersion
        management.get("/actuator/health/readiness").statusCode() shouldBe OK
        management.get("/actuator/prometheus").body() shouldContain "jvm_threads"
        // Only Traefik reaches the API's own port, where X-Forwarded-For counts (D-0108, D-0190).
        oauth.get("/actuator/prometheus").body() shouldNotContain "jvm_threads"
    }

    @Test
    fun `domain failures become problem details`() {
        listOf(
            "missing" to NOT_FOUND,
            "invalid" to BAD_REQUEST,
            "stale" to CONFLICT,
            "unpublished" to SERVICE_UNAVAILABLE,
        ).forEach { (probe, status) ->
            val response = oauth.getWithToken("/api/v1/probes/$probe", token)
            response.statusCode() shouldBe status
            response.headers().firstValue("Content-Type").orElse("") shouldBe "application/problem+json"
        }
    }

    @Test
    fun `a body that cannot be read is answered with what is wrong and where`() {
        listOf(
            """{"name": "a", "count": 1, "kind": "LEFT", "parts": [{"size": 1}, {"size": 2}]}""" to null,
            """{"name": "a", "count": 1, "kind": "LEFT", "parts": [{"size": 1}, {}]}""" to
                "parts[1].size is missing or has the wrong type",
            """{"name": null, "count": 1, "kind": "LEFT", "parts": []}""" to "name is required",
            """{"name": "a", "count": 1, "kind": "UP", "parts": []}""" to "kind must be one of LEFT, RIGHT",
            """{"name": "a", "count": "x", "kind": "LEFT", "parts": []}""" to "count has the wrong type or format",
            """{"name": "a", "count": 99999999999, "kind": "LEFT", "parts": []}""" to "count is out of range",
            """{"name": "a", "count": -1, "kind": "LEFT", "parts": []}""" to "The body: count must not be negative",
            "[]" to "The body is missing or has the wrong type",
            "{\n\"name\": }" to "The body is not valid JSON at line 2",
            "" to "The request needs a body",
        ).forEach { (body, problem) ->
            val answer = oauth.postJson("/api/v1/probes/bodies", token, body)
            if (problem == null) answer.statusCode() shouldBe OK else oauth.json(answer)["detail"] shouldBe problem
        }
    }

    @Test
    fun `a failure nobody expected is a problem detail too`() {
        val answer = oauth.getWithToken("/api/v1/probes/broken", token)

        answer.statusCode() shouldBe SERVER_ERROR
        answer.headers().firstValue("Content-Type").orElse("") shouldBe "application/problem+json"
        oauth.json(answer) shouldBe mapOf("status" to SERVER_ERROR, "title" to "Internal Server Error")
    }

    @Test
    fun `forwarded client addresses are honoured only from a trusted proxy`() {
        // The test talks to the API from 127.0.0.1, which is trusted like the Gateway.
        val request =
            HttpRequest
                .newBuilder(URI("http://localhost:$port/api/v1/probes/client"))
                .header("Authorization", "Bearer $token")
                .header("X-Forwarded-For", "203.0.113.7")
                .GET()
        http.send(request.build(), HttpResponse.BodyHandlers.ofString()).body() shouldBe "203.0.113.7"
    }

    @Test
    fun `by default only loopback proxies are trusted`() {
        val trusted = Regex(environment.getRequiredProperty("server.tomcat.remoteip.internal-proxies"))

        trusted.matches("127.0.0.1") shouldBe true
        trusted.matches("10.42.0.17") shouldBe false
        trusted.matches("192.168.1.2") shouldBe false
    }

    @Test
    fun `successful changes are audited with the caller and target`() {
        val response = oauth.postWithToken("/api/v1/probes/bedwars/actions", token)

        response.statusCode() shouldBe ACCEPTED
        jdbc
            .sql(
                "select actor_type || ':' || actor_id || ' ' || action || ' ' || target_type || ' ' || target_id " +
                    "from audit_log where target_id = 'bedwars'",
            ).query(String::class.java)
            .single() shouldBe "CLIENT:test-client POST /api/v1/probes/{probeId}/actions probes bedwars"
    }

    @Test
    fun `the committed OpenAPI contract matches the API`() {
        val contract = oauth.getWithToken("/api/openapi.yaml", token)
        contract.statusCode() shouldBe OK
        GoldenFiles.assertMatches(Path.of("../../contracts/openapi/openapi.yaml"), contract.body())
    }

    private companion object {
        const val SERVER_ERROR = 500
        const val SERVICE_UNAVAILABLE = 503
        const val OK = 200
        const val ACCEPTED = 202
        const val BAD_REQUEST = 400
        const val NOT_FOUND = 404
        const val CONFLICT = 409
    }
}
