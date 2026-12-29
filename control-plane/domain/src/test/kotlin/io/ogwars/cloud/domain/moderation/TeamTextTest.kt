package io.ogwars.cloud.domain.moderation

import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class TeamTextTest {
    @Test
    fun `it may have several lines and signs of any language`() {
        shouldNotThrowAny { TeamText.requireValid("Sagt, es war der Bruder.\n§ 2:\t信じられない") }
        shouldNotThrowAny { TeamText.requireValid("x".repeat(TeamText.MAX_LENGTH)) }
    }

    @ParameterizedTest
    @ValueSource(strings = ["", " \n ", "a\u0000b", "a\u001b[31m"])
    fun `one that says nothing or hides something is refused`(text: String) {
        shouldThrow<IllegalArgumentException> { TeamText.requireValid(text) }
    }

    @Test
    fun `it has an end`() {
        shouldThrow<IllegalArgumentException> { TeamText.requireValid("x".repeat(TeamText.MAX_LENGTH + 1)) }
    }

    @Test
    fun `lines end alike, whatever wrote them`() {
        TeamText.of(" Asked twice\r\nSaid no\n") shouldBe "Asked twice\nSaid no"
    }
}
