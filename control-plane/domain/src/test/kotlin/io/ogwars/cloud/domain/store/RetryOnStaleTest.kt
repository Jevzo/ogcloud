package io.ogwars.cloud.domain.store

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class RetryOnStaleTest {
    private var tries = 0

    @Test
    fun `a change that met another one is made again on top of it`() {
        retryOnStale(attempts = 3) { if (++tries < 3) throw StaleUpdateException("changed") else "saved" } shouldBe
            "saved"

        tries shouldBe 3
    }

    @Test
    fun `a record that keeps changing ends the tries without a result`() {
        retryOnStale<String>(attempts = 3) {
            tries++
            throw StaleUpdateException("changed")
        } shouldBe null

        tries shouldBe 3
    }

    @Test
    fun `any other failure is not tried again`() {
        shouldThrow<NoSuchElementException> {
            retryOnStale<String>(attempts = 3) {
                tries++
                throw NoSuchElementException("gone")
            }
        }

        tries shouldBe 1
    }
}
