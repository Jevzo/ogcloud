package io.ogwars.cloud.domain.privacy

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MentionsTest {
    private val steve = Mentions("0192d2c1-0000-7000-8000-000000000042", setOf("Steve_1", ".Bed Rock", ""))

    @Test
    fun `a person is found by id and by name, in any case`() {
        steve.isIn("op steve_1") shouldBe true
        steve.isIn("kick .bed rock now") shouldBe true
        steve.isIn("kick 0192D2C1-0000-7000-8000-000000000042") shouldBe true
    }

    @Test
    fun `parts of other names are not them`() {
        steve.isIn("op Steve_10") shouldBe false
        steve.isIn("op MySteve_1") shouldBe false
        steve.isIn("say nobody") shouldBe false
    }

    @Test
    fun `only the person's name is replaced`() {
        steve.replaceIn("op Steve_1 and Steve_10", "erased-\$1") shouldBe "op erased-\$1 and Steve_10"
    }
}
