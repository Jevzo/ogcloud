package io.ogwars.cloud.domain.moderation

import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.FieldSource
import java.time.Duration
import java.util.UUID

class ChatRuleTest {
    @ParameterizedTest
    @FieldSource("usable")
    fun `takes what servers can judge by`(check: ChatCheck) {
        shouldNotThrowAny { rule(check).requireValid() }
    }

    @ParameterizedTest
    @FieldSource("useless")
    fun `refuses what no server could judge by`(check: ChatCheck) {
        shouldThrow<IllegalArgumentException> { rule(check).requireValid() }
    }

    @Test
    fun `its name is what a case is about, so it fits there`() {
        val links = ChatCheck.Links(emptyList())
        listOf("", " Links", "a".repeat(71), "Li\nks").forEach {
            shouldThrow<IllegalArgumentException> { rule(links).copy(name = it).requireValid() }
        }
    }

    @Test
    fun `punishes only while it is on`() {
        val punishing = rule(ChatCheck.Links(emptyList()), RulePunishment(UUID(0, 1), 3, Duration.ofMinutes(10)))

        punishing.punishes shouldBe true
        punishing.copy(enabled = false).punishes shouldBe false
        punishing.copy(punishment = null).punishes shouldBe false
    }

    @Test
    fun `counts at least one message, within a day`() {
        listOf(0 to Duration.ofMinutes(1), 101 to Duration.ofMinutes(1), 1 to Duration.ZERO, 1 to Duration.ofHours(25))
            .forEach { (hits, within) ->
                shouldThrow<IllegalArgumentException> { RulePunishment(UUID(0, 1), hits, within) }
            }
    }

    private fun rule(
        check: ChatCheck,
        punishment: RulePunishment? = null,
    ) = ChatRule(UUID(0, 9), "Links", enabled = true, check, punishment)

    companion object {
        @JvmField
        val usable =
            listOf(
                ChatCheck.Words(listOf("idiot", "*dumb*", "go home")),
                ChatCheck.Links(emptyList()),
                ChatCheck.Links(listOf("example.com", "play.example.co.uk", "müller.de")),
                ChatCheck.Repeats(Duration.ofSeconds(30)),
                ChatCheck.Capitals(percent = 70, letters = 8),
            )

        @JvmField
        val useless =
            listOf(
                ChatCheck.Words(emptyList()),
                ChatCheck.Words(listOf("idiot", "Idiot")),
                ChatCheck.Words(listOf("***")),
                ChatCheck.Words(List(501) { "word$it" }),
                ChatCheck.Links(listOf("https://example.com")),
                ChatCheck.Links(listOf("example.com/page")),
                ChatCheck.Links(listOf("*.example.com")),
                ChatCheck.Links(listOf("example")),
                ChatCheck.Repeats(Duration.ZERO),
                ChatCheck.Repeats(Duration.ofMinutes(11)),
                ChatCheck.Capitals(percent = 0, letters = 8),
                ChatCheck.Capitals(percent = 101, letters = 8),
                ChatCheck.Capitals(percent = 70, letters = 0),
            )
    }
}
