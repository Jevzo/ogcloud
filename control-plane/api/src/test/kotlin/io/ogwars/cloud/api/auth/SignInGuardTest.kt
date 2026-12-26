package io.ogwars.cloud.api.auth

import io.ogwars.cloud.api.web.RateLimitProperties
import io.ogwars.cloud.apitest.ApiTest
import io.ogwars.cloud.apitest.OAuthHttp
import io.ogwars.cloud.apitest.TEST_ISSUER
import io.ogwars.cloud.apitest.TestAuthenticators
import io.ogwars.cloud.apitest.TestUsers
import io.ogwars.cloud.domain.audit.AuditFilter
import io.ogwars.cloud.domain.store.AuditLogStore
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.domain.user.WebUser
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.security.crypto.password.PasswordEncoder
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

/** Wrong passwords and codes count against the account, whatever addresses they come from (D-0293). */
@ApiTest
class SignInGuardTest(
    @LocalServerPort port: Int,
    @Autowired private val users: WebUserStore,
    @Autowired passwords: PasswordEncoder,
    @Autowired private val audit: AuditLogStore,
    @Autowired limits: RateLimitProperties,
) {
    private val oauth = OAuthHttp(port)
    private val testUsers = TestUsers(users, passwords)
    private val authenticators = TestAuthenticators(oauth, testUsers)
    private val attempts = limits.account.capacity

    @Test
    fun `wrong passwords from many addresses hold back the account, and only that one`() {
        val user = testUsers.create()

        val refused = (1..attempts).map { oauth.enterPassword(user.username, "guess $it", from = "198.51.100.$it") }

        refused.map { it.query }.toSet() shouldBe setOf("error")
        oauth.enterPassword(user.username, TestUsers.PASSWORD).query shouldBe "error=wait"
        // The email names the same account.
        oauth.enterPassword(user.email, TestUsers.PASSWORD).query shouldBe "error=wait"
        signsIn(testUsers.create())
        failures(user, attempts) shouldBe List(attempts) { "account.wrong-password" }
    }

    @Test
    fun `a name nobody has is held back too, so it cannot be told apart`() {
        val name = "nobody-${UUID.randomUUID()}"

        repeat(attempts) { oauth.enterPassword(name, "guess $it").query shouldBe "error" }

        oauth.enterPassword(name, "one more").query shouldBe "error=wait"
        audit
            .list(AuditFilter.NONE, before = null, limit = RECENT)
            .filter { name in it.toString() }
            .shouldBeEmpty()
    }

    @Test
    fun `a disabled user is refused with the right password too`() {
        val user = testUsers.create()
        users.update(0, user.copy(enabled = false))

        oauth.enterPassword(user.username, TestUsers.PASSWORD).query shouldBe "error"
    }

    @Test
    fun `the right password starts the count over`() {
        val user = testUsers.create()

        repeat(2) {
            repeat(attempts - 1) { oauth.enterPassword(user.username, "guess $it") }
            signsIn(user)
        }
    }

    @Test
    fun `wrong codes hold back the second factor, and the right password does not clear them`() {
        val user = testUsers.create()
        val secret = authenticators.enroll(user)

        repeat(attempts) { enterCode(user, WRONG_CODE).query shouldBe "error" }

        enterCode(user, authenticators.code(secret)).query shouldBe "error=wait"
        failures(user, attempts) shouldBe List(attempts) { "account.wrong-code" }
    }

    @Test
    fun `a stolen access token cannot guess the password without limit`() {
        val user = testUsers.create()
        val token = testUsers.token(user)
        val change = { current: String ->
            oauth.call(
                "PUT",
                "/api/v1/me/password",
                token,
                mapOf("currentPassword" to current, "newPassword" to "another long password"),
            )
        }

        repeat(attempts) { change("guess $it").statusCode() shouldBe BAD_REQUEST }

        val heldBack = change(TestUsers.PASSWORD)
        heldBack.statusCode() shouldBe TOO_MANY_REQUESTS
        heldBack.headers().firstValue("Retry-After").isPresent shouldBe true
        failures(user, attempts) shouldBe List(attempts) { "account.wrong-password" }
    }

    private fun signsIn(user: WebUser) {
        oauth.enterPassword(user.username, TestUsers.PASSWORD).toString() shouldNotContain "error"
    }

    private fun enterCode(
        user: WebUser,
        code: String,
    ) = oauth
        .authorize(FirstPartyClients.WEB, WEB_REDIRECT, user.username, TestUsers.PASSWORD, VERIFIER, { code })
        .also { it.path shouldStartWith OAuthHttp.MFA_PAGE }

    /** The recorded failures of [user] once there are [count]; they are written beside the answer, not before it. */
    private fun failures(
        user: WebUser,
        count: Int,
    ): List<String> =
        runBlocking {
            val filter = AuditFilter(targetType = "users", targetId = user.id.toString())
            eventually(10.seconds) {
                audit.list(filter, before = null, limit = RECENT).map { it.action }.also { it.size shouldBe count }
            }
        }

    private companion object {
        const val WEB_REDIRECT = "$TEST_ISSUER/auth/callback"
        const val VERIFIER = "a-verifier-that-is-long-enough-for-the-pkce-rules-0123456789"
        const val WRONG_CODE = "000000"
        const val RECENT = 100
        const val BAD_REQUEST = 400
        const val TOO_MANY_REQUESTS = 429
    }
}
