package io.ogwars.cloud.api.auth

import io.ogwars.cloud.api.audit.AuditTrail
import io.ogwars.cloud.api.web.RateLimitProperties
import io.ogwars.cloud.api.web.retryAfterSeconds
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.common.sha256Hex
import io.ogwars.cloud.domain.store.RateLimiter
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration
import org.springframework.security.authentication.AccountStatusException
import org.springframework.security.authentication.AuthenticationProvider
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.authentication.dao.DaoAuthenticationProvider
import org.springframework.security.core.Authentication
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.util.UUID
import java.util.concurrent.Executor

/** What can be guessed at an account. Each is counted on its own, so a known password never clears wrong codes. */
enum class SignInSecret(
    internal val bucket: String,
    internal val failure: String,
) {
    PASSWORD("account-password", "account.wrong-password"),
    CODE("account-code", "account.wrong-code"),
}

/** Whom an attempt is counted against. */
class SignInAccount private constructor(
    internal val key: String,
    internal val userId: UUID?,
) {
    companion object {
        fun of(userId: UUID) = SignInAccount(userId.toString(), userId)

        /** A [login] nobody has is counted like any other, so being held back does not tell which names exist. */
        fun unknown(login: String) = SignInAccount(sha256Hex(login.lowercase()), null)
    }
}

/** Too many wrong attempts in a row at one account's password or codes. */
class HeldBackException(
    val retryAfter: Duration,
) : AccountStatusException(
        "Too many wrong attempts at this account. Try again in ${retryAfter.retryAfterSeconds()} seconds.",
    )

/**
 * Counts wrong passwords and codes against the account they were tried on, whatever addresses they come from, and puts
 * them into the audit log (D-0293). Passkeys hold nothing to guess, so they are never held back.
 */
@Component
class SignInGuard(
    private val limiter: RateLimiter,
    private val limits: RateLimitProperties,
    private val trail: AuditTrail,
    @Qualifier(TaskExecutionAutoConfiguration.APPLICATION_TASK_EXECUTOR_BEAN_NAME) private val background: Executor,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Whether [attempt] at [account]'s [secret] is right; throws [HeldBackException] without trying once held back. */
    fun check(
        account: SignInAccount,
        secret: SignInSecret,
        attempt: () -> Boolean,
    ): Boolean {
        admit(account, secret)
        return attempt().also { right -> if (right) right(account, secret) else wrong(account, secret) }
    }

    /** Counts an attempt before it is made, so many at once cannot slip through. */
    fun admit(
        account: SignInAccount,
        secret: SignInSecret,
    ) {
        val decision = limiter.tryAcquire(secret.bucket, account.key, limits.account, clock.instant())
        if (!decision.allowed) throw HeldBackException(decision.retryAfter)
    }

    fun right(
        account: SignInAccount,
        secret: SignInSecret,
    ) = limiter.refill(secret.bucket, account.key)

    /**
     * Recorded beside the answer: waiting for the write would tell an account that exists from one that does not, and
     * a caller's transaction that fails on the wrong attempt would take the entry with it.
     */
    fun wrong(
        account: SignInAccount,
        secret: SignInSecret,
    ) {
        val userId = account.userId ?: return
        background.execute {
            try {
                trail.record(ACTOR, secret.failure, TARGET_TYPE, userId.toString())
            } catch (e: RuntimeException) {
                log.error("Could not record '{}' for user {}", secret.failure, userId, e)
            }
        }
    }

    private companion object {
        /** Whoever tried is unknown. */
        val ACTOR = Actor.system("sign-in")
        const val TARGET_TYPE = "users"
    }
}

/** The login form's password check, behind the [guard]; Spring Security takes it as the one provider there is. */
@Component
class PasswordSignIn(
    private val users: WebUserDetails,
    encoder: PasswordEncoder,
    private val guard: SignInGuard,
) : AuthenticationProvider {
    private val passwords = DaoAuthenticationProvider(users).apply { setPasswordEncoder(encoder) }

    override fun authenticate(authentication: Authentication): Authentication? {
        val login = authentication.name
        val account = users.find(login)?.let { SignInAccount.of(it.id) } ?: SignInAccount.unknown(login)
        guard.admit(account, SignInSecret.PASSWORD)
        val signedIn =
            try {
                passwords.authenticate(authentication)
            } catch (e: BadCredentialsException) {
                guard.wrong(account, SignInSecret.PASSWORD)
                throw e
            }
        guard.right(account, SignInSecret.PASSWORD)
        return signedIn
    }

    override fun supports(authentication: Class<*>): Boolean = passwords.supports(authentication)
}
