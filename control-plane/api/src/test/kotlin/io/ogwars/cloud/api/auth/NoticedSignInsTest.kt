package io.ogwars.cloud.api.auth

import io.kotest.assertions.throwables.shouldThrow
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.jupiter.api.Test
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService
import org.springframework.transaction.support.TransactionOperations

class NoticedSignInsTest {
    private val started = mockk<OAuth2Authorization> { every { accessToken } returns null }
    private val redeemed =
        mockk<OAuth2Authorization> {
            every { id } returns "login"
            every { authorizationGrantType } returns AuthorizationGrantType.AUTHORIZATION_CODE
            every { accessToken } returns mockk()
        }
    private val stored = mockk<OAuth2AuthorizationService>(relaxUnitFun = true)
    private val notice = mockk<(OAuth2Authorization) -> Unit>(relaxed = true)
    private val signIns = NoticedSignIns(stored, TransactionOperations.withoutTransaction(), notice)

    @Test
    fun `a sign-in is noted as its code is redeemed, and a refresh is not`() {
        every { stored.findById("login") } returnsMany listOf(started, redeemed)

        repeat(2) { signIns.save(redeemed) }

        verifyOrder {
            notice(redeemed)
            stored.save(redeemed)
            stored.save(redeemed)
        }
        verify(exactly = 1) { notice(any()) }
    }

    @Test
    fun `a sign-in that cannot be noted leaves no login behind`() {
        every { stored.findById("login") } returns started
        every { notice(redeemed) } throws IllegalStateException("the audit log is full")

        shouldThrow<IllegalStateException> { signIns.save(redeemed) }

        verify(exactly = 0) { stored.save(any()) }
    }
}
