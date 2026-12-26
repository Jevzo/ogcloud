package io.ogwars.cloud.api.auth.mfa

import io.ogwars.cloud.domain.store.Revisioned
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.domain.user.BuiltInRole
import io.ogwars.cloud.domain.user.WebUser
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import org.springframework.security.authentication.DisabledException
import org.springframework.security.web.webauthn.api.PublicKeyCredentialUserEntity
import org.springframework.security.web.webauthn.management.RelyingPartyAuthenticationRequest
import org.springframework.security.web.webauthn.management.WebAuthnRelyingPartyOperations
import java.time.Instant
import java.util.UUID

class EnabledUsersPasskeysTest {
    private val user =
        WebUser(UUID.randomUUID(), "steve", "steve@example.com", "{bcrypt}x", BuiltInRole.VIEWER.id, Instant.EPOCH)
    private val request = mockk<RelyingPartyAuthenticationRequest>()
    private val entity = mockk<PublicKeyCredentialUserEntity> { every { name } returns user.id.toString() }
    private val spring = mockk<WebAuthnRelyingPartyOperations> { every { authenticate(request) } returns entity }
    private val users = mockk<WebUserStore>()
    private val passkeys = EnabledUsersPasskeys(spring, users)

    @Test
    fun `a passkey signs its user in`() {
        every { users.find(user.id) } returns Revisioned(user, 1)

        passkeys.authenticate(request) shouldBe entity
    }

    @Test
    fun `a disabled or deleted user's passkey signs nobody in`() {
        listOf(Revisioned(user.copy(enabled = false), 1), null).forEach { stored ->
            every { users.find(user.id) } returns stored

            shouldThrow<DisabledException> { passkeys.authenticate(request) }
        }
    }
}
