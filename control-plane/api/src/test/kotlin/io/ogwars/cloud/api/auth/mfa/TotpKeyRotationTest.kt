package io.ogwars.cloud.api.auth.mfa

import io.ogwars.cloud.api.auth.AuthProperties
import io.ogwars.cloud.api.auth.SecretCipher
import io.ogwars.cloud.api.auth.SignInGuard
import io.ogwars.cloud.apitest.ApiTest
import io.ogwars.cloud.apitest.TEST_TOTP_KEY
import io.ogwars.cloud.apitest.TEST_TOTP_KEY_ID
import io.ogwars.cloud.apitest.TestUsers
import io.ogwars.cloud.domain.store.LockManager
import io.ogwars.cloud.domain.store.TotpStore
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.service.SecretGenerator
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.security.crypto.password.PasswordEncoder
import java.security.SecureRandom
import java.time.Clock
import java.util.Base64

@ApiTest
class TotpKeyRotationTest(
    @Autowired users: WebUserStore,
    @Autowired passwords: PasswordEncoder,
    @Autowired private val totps: TotpStore,
    @Autowired private val locks: LockManager,
    @Autowired private val properties: AuthProperties,
    @Autowired private val guard: FactorGuard,
    @Autowired private val signIns: SignInGuard,
    @Autowired private val secrets: SecretGenerator,
    @Autowired private val clock: Clock,
) {
    private val user = TestUsers(users, passwords).create()
    private val newKey = Base64.getEncoder().encodeToString(ByteArray(AES_256) { 7 })

    @Test
    fun `authenticators move to the key in use, and only then can the old key go`() {
        val started = service(TEST_TOTP_KEY_ID).startEnrollment(user)
        try {
            shouldThrow<IllegalStateException> { rotation("new", without = TEST_TOTP_KEY_ID).start() }

            rotation("new").run()

            totps.find(user.id)?.keyId shouldBe "new"
            service("new", without = TEST_TOTP_KEY_ID).resumeOrStart(user, started.fingerprint) shouldBe started
            rotation("new", without = TEST_TOTP_KEY_ID).start()
        } finally {
            // Other tests share the database and know only their own key.
            rotation(TEST_TOTP_KEY_ID).run()
        }
        totps.find(user.id)?.keyId shouldBe TEST_TOTP_KEY_ID
    }

    private fun TotpKeyRotation.start() = afterSingletonsInstantiated()

    private fun rotation(
        active: String,
        without: String? = null,
    ) = TotpKeyRotation(service(active, without), locks)

    private fun service(
        active: String,
        without: String? = null,
    ): TotpService {
        val keys = mapOf(TEST_TOTP_KEY_ID to TEST_TOTP_KEY, "new" to newKey) - setOfNotNull(without)
        val cipher = SecretCipher.of(AuthProperties.Totp(keys, active), SecureRandom())
        return TotpService(totps, guard, signIns, cipher, secrets, properties, clock)
    }

    private companion object {
        const val AES_256 = 32
    }
}
