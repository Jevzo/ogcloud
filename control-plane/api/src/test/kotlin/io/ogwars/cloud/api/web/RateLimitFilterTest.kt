package io.ogwars.cloud.api.web

import io.ogwars.cloud.domain.store.RateDecision
import io.ogwars.cloud.domain.store.RateLimit
import io.ogwars.cloud.domain.store.RateLimiter
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

class RateLimitFilterTest {
    private val limits = RateLimitProperties()
    private val taken = mutableListOf<Triple<String, String, RateLimit>>()
    private val sessions = mutableListOf<String>()
    private var decision = RateDecision(true, Duration.ZERO)
    private val limiter =
        object : RateLimiter {
            override fun tryAcquire(
                bucket: String,
                client: String,
                limit: RateLimit,
                at: Instant,
            ): RateDecision {
                if (bucket == "sessions") sessions += client else taken += Triple(bucket, client, limit)
                return decision
            }

            override fun refill(
                bucket: String,
                client: String,
            ) = error("The filter never refills a bucket")
        }
    private val filter = RateLimitFilter({ limiter }, limits, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC))

    @Test
    fun `sign-in endpoints use the strict bucket, the rest the API bucket`() {
        run("POST", "/login")
        run("POST", "/oauth2/token")
        run("POST", "/webauthn/authenticate/options")
        run("POST", "/api/v1/me/minecraft-link/confirm")
        run("GET", "/api/v1/users")
        run("GET", "/oauth2/jwks")

        taken.map { it.first } shouldBe listOf("auth", "auth", "auth", "auth", "api", "api")
        taken.first().third shouldBe limits.auth
        taken.first().second shouldBe "203.0.113.7"
    }

    @Test
    fun `the addresses of one IPv6 network share a bucket`() {
        listOf("2001:db8:1:2::1", "2001:db8:1:2:ffff::9", "2001:db8:1:3::1", "::ffff:203.0.113.7").forEach { address ->
            val request = MockHttpServletRequest("POST", "/login").apply { remoteAddr = address }
            filter.doFilter(request, MockHttpServletResponse(), MockFilterChain())
        }

        taken.map { it.second } shouldBe
            listOf("2001:db8:1:2:0:0:0:0", "2001:db8:1:2:0:0:0:0", "2001:db8:1:3:0:0:0:0", "203.0.113.7")
    }

    @Test
    fun `password checks behind a token use the strict bucket`() {
        run("DELETE", "/api/v1/me/passkeys/mCrA7k1y0bMq")
        run("PUT", "/api/v1/me/password")
        run("GET", "/login/mfa/totp-setup")
        run("PUT", "/api/v1/me/passkeys/mCrA7k1y0bMq")

        taken.map { it.first } shouldBe listOf("auth", "auth", "auth", "api")
    }

    @Test
    fun `loading the sign-in pages uses their own bucket, and their assets none`() {
        run("GET", "/login")
        run("GET", "/login/state")
        run("GET", "/login/passkeys/new")
        run("GET", "/login/assets/index-Bjo2N0NT.js")

        taken.map { it.first } shouldBe listOf("pages", "pages", "pages")
        taken.first().third shouldBe limits.pages
    }

    @Test
    fun `whatever else may start a login session uses the pages' bucket too`() {
        // Checking a form's CSRF token starts a session when there is none.
        run("POST", "/.well-known/x")
        run("PUT", "/oauth2/x")
        run("HEAD", "/login")
        run("GET", "/.well-known/openid-configuration")

        taken.map { it.first } shouldBe listOf("pages", "pages", "pages", "api")
    }

    @Test
    fun `everybody's new login sessions share one more bucket, which other requests leave alone`() {
        run("GET", "/login/state")
        run("POST", "/login")
        run("POST", "/webauthn/authenticate/options")
        run("POST", "/oauth2/x")
        sessions shouldBe List(4) { "all" }

        run("POST", "/oauth2/token")
        run("GET", "/oauth2/jwks")
        run("GET", "/api/v1/users")
        sessions.size shouldBe 4
    }

    @Test
    fun `a token refresh uses its own bucket, other grants the strict one`() {
        run("POST", "/oauth2/token", "grant_type" to "refresh_token")
        run("POST", "/oauth2/token", "grant_type" to "authorization_code")
        run("POST", "/oauth2/token", "grant_type" to "client_credentials")

        taken.map { it.first } shouldBe listOf("refresh", "auth", "auth")
        taken.first().third shouldBe limits.refresh
    }

    @Test
    fun `a refresh that brings a client secret uses the strict bucket, since the secret can be guessed`() {
        run("POST", "/oauth2/token", "grant_type" to "refresh_token", "client_secret" to "guess")
        run("POST", "/oauth2/token", "grant_type" to "refresh_token") {
            addHeader("Authorization", "Basic Z3JhZmFuYTpndWVzcw==")
        }

        taken.map { it.first } shouldBe listOf("auth", "auth")
    }

    @Test
    fun `an empty bucket answers 429 with Retry-After`() {
        decision = RateDecision(false, Duration.ofMillis(1500))

        val response = run("POST", "/login")

        response.status shouldBe TOO_MANY_REQUESTS
        response.getHeader("Retry-After") shouldBe "2"
        response.contentType shouldBe "application/problem+json"
    }

    @Test
    fun `a browser's sign-in form goes back to its page with a note`() {
        decision = RateDecision(false, Duration.ofSeconds(6))
        val browser: MockHttpServletRequest.() -> Unit = { addHeader("Accept", "text/html,application/xhtml+xml") }

        run("POST", "/login", prepare = browser).redirectedUrl shouldBe "/login?error=limited"
        run("POST", "/login/mfa/totp", prepare = browser).redirectedUrl shouldBe "/login/mfa?error=limited"
        run("POST", "/login/mfa/totp-setup", prepare = browser).redirectedUrl shouldBe "/login/mfa?error=limited"
        // The dashboard's sign-out reads the status, and going on to a page would look like success.
        run("POST", "/login/logout").status shouldBe TOO_MANY_REQUESTS
        run("GET", "/login", prepare = browser).status shouldBe TOO_MANY_REQUESTS
    }

    private fun run(
        method: String,
        path: String,
        vararg parameters: Pair<String, String>,
        prepare: MockHttpServletRequest.() -> Unit = {},
    ): MockHttpServletResponse {
        val request =
            MockHttpServletRequest(method, path).apply {
                remoteAddr = "203.0.113.7"
                parameters.forEach { (name, value) -> addParameter(name, value) }
                prepare()
            }
        return MockHttpServletResponse().also { filter.doFilter(request, it, MockFilterChain()) }
    }

    private companion object {
        const val TOO_MANY_REQUESTS = 429
    }
}
