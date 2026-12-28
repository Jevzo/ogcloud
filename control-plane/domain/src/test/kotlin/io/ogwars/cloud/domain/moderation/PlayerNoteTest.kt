package io.ogwars.cloud.domain.moderation

import io.ogwars.cloud.domain.punishment.MODERATOR
import io.ogwars.cloud.domain.server.T0
import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrow
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.util.UUID

class PlayerNoteTest {
    private fun note(text: String) = PlayerNote(UUID.randomUUID(), UUID.randomUUID(), text, MODERATOR, T0)

    @Test
    fun `a note may have several lines and signs of any language`() {
        shouldNotThrowAny { note("Sagt, es war der Bruder.\n§ 2:\t信じられない").requireValid() }
        shouldNotThrowAny { note("x".repeat(PlayerNote.MAX_LENGTH)).requireValid() }
    }

    @ParameterizedTest
    @ValueSource(strings = ["", " \n ", "a\u0000b", "a\u001b[31m"])
    fun `a note that says nothing or hides something is refused`(text: String) {
        shouldThrow<IllegalArgumentException> { note(text).requireValid() }
    }

    @Test
    fun `a note has an end`() {
        shouldThrow<IllegalArgumentException> { note("x".repeat(PlayerNote.MAX_LENGTH + 1)).requireValid() }
    }
}
