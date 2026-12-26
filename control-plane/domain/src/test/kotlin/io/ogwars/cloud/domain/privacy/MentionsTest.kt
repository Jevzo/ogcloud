package io.ogwars.cloud.domain.privacy

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MentionsTest {
    private val id = "0192d2c1-0000-7000-8000-000000000042"
    private val steve = Mentions(id, setOf("Steve_1", ".Bed Rock", "admin", ""))

    private fun inCommand(line: String) = steve.areIn(mapOf("command" to line))

    @Test
    fun `a person is found by id and by name, in any case`() {
        inCommand("op steve_1") shouldBe true
        inCommand("kick .bed rock now") shouldBe true
        inCommand("kick ${id.uppercase()}") shouldBe true
    }

    @Test
    fun `parts of other names are not them`() {
        inCommand("op Steve_10") shouldBe false
        inCommand("op MySteve_1") shouldBe false
        inCommand("say nobody") shouldBe false
    }

    @Test
    fun `only the person's name is replaced, and what OgCloud wrote itself keeps a word that is also a name`() {
        val held =
            mapOf(
                "command" to "op Steve_1 and Steve_10",
                "display.chatPrefix" to "nothing \u2192 [Admin]",
                "roleId" to "viewer \u2192 admin",
                "linkedUser" to id,
            )

        steve.replaceIn(held, "erased-\$1") shouldBe
            mapOf(
                "command" to "op erased-\$1 and Steve_10",
                "display.chatPrefix" to "nothing \u2192 [erased-\$1]",
                "roleId" to "viewer \u2192 admin",
                "linkedUser" to "erased-\$1",
            )
        steve.areIn(mapOf("roleId" to "viewer \u2192 admin")) shouldBe false
    }
}
