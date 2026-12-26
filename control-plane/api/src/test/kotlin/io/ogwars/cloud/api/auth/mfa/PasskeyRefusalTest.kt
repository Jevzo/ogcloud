package io.ogwars.cloud.api.auth.mfa

import io.ogwars.cloud.domain.common.OutageDetector
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.core.AuthenticationException
import org.springframework.security.web.webauthn.authentication.WebAuthnAuthenticationProvider
import org.springframework.security.web.webauthn.authentication.WebAuthnAuthenticationRequestToken
import org.springframework.security.web.webauthn.management.WebAuthnRelyingPartyOperations
import java.net.ConnectException

class PasskeyRefusalTest {
    private val response = MockHttpServletResponse()
    private val refusal = PasskeyRefusal(listOf(OutageDetector { it is ConnectException }))

    @Test
    fun `a wrong passkey is refused`() {
        refusal.onAuthenticationFailure(MockHttpServletRequest(), response, checking(IllegalArgumentException("wrong")))

        response.status shouldBe 401
    }

    @Test
    fun `a passkey nobody could check is not taken for a wrong one`() {
        val away = checking(IllegalStateException(ConnectException("PostgreSQL")))

        shouldThrow<AuthenticationException> {
            refusal.onAuthenticationFailure(MockHttpServletRequest(), response, away)
        } shouldBe away
    }

    /** What Spring makes of [failure] while it checks a passkey. */
    private fun checking(failure: Exception): AuthenticationException {
        val passkeys = mockk<WebAuthnRelyingPartyOperations> { every { authenticate(any()) } throws failure }
        return shouldThrow<AuthenticationException> {
            WebAuthnAuthenticationProvider(passkeys, mockk()).authenticate(
                WebAuthnAuthenticationRequestToken(mockk()),
            )
        }
    }
}
