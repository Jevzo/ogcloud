package io.ogwars.cloud.domain.user

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AccountNamesTest {
    @Test
    fun `names are trimmed`() {
        AccountNames.username(" Jevzo ") shouldBe "Jevzo"
        AccountNames.email(" steve@example.com\n") shouldBe "steve@example.com"
        AccountNames.name("A role", " Night shift ") shouldBe "Night shift"
    }

    @Test
    fun `names nobody could read or store are refused`() {
        listOf("   ", "ab", "x".repeat(33), "Ste\u0000ve").forEach {
            shouldThrow<IllegalArgumentException> { AccountNames.username(it) }
        }
        listOf("@", "steve@", "@example.com", "a@b@c", "st eve@example.com", "${"x".repeat(251)}@b.c").forEach {
            shouldThrow<IllegalArgumentException> { AccountNames.email(it) }
        }
        listOf(" ", "x".repeat(65), "CI\u0007").forEach {
            shouldThrow<IllegalArgumentException> { AccountNames.name("A client", it) }
        }
    }
}
