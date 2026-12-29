package io.ogwars.cloud.domain.privacy

import io.ogwars.cloud.domain.server.T0
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MentionsTest {
    private val id = "0192d2c1-0000-7000-8000-000000000042"
    private val steve = Mentions(Person(id, setOf("Steve_1", ".Bed Rock", "admin", "")))

    private fun inCommand(line: String) = steve.areIn(mapOf("command" to line), T0)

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
    fun `in a file's name an underscore stands between words`() {
        val steve = Mentions(Person(id, setOf("Steve")), Mentions.FILE_NAME_LETTERS)

        fun renamed(name: String) = steve.replaceIn(mapOf("reason" to name), T0, "erased").getValue("reason")

        renamed("griefing_Steve_2.png") shouldBe "griefing_erased_2.png"
        renamed("Steves house.png") shouldBe "Steves house.png"
    }

    @Test
    fun `a name they gave up is theirs only in what was written before that`() {
        val names = UsedName.inTurn(T0.minusSeconds(60), listOf(FormerName("Steve", usedUntil = T0)), "Alex")
        val alex = Mentions(Person(id, names))
        val note = mapOf("reason" to "Steve said sorry")

        alex.replaceIn(note, T0.minusSeconds(1), "erased") shouldBe mapOf("reason" to "erased said sorry")
        alex.replaceIn(note, T0, "erased") shouldBe note
        alex.areIn(mapOf("roleId" to "steve"), T0.minusSeconds(1)) shouldBe false
        alex.terms shouldBe setOf("Alex", "Steve", id)
    }

    @Test
    fun `a name somebody had before them is theirs only since they took it`() {
        val former = listOf(FormerName("Paul", usedUntil = T0), FormerName("P4ul", usedUntil = T0.minusSeconds(60)))
        val paul = Mentions(Person(id, UsedName.inTurn(T0.minusSeconds(120), former, "Alex")))

        fun means(
            name: String,
            secondsBefore: Long,
        ) = paul.areIn(mapOf("reason" to "$name is Quinn, 14 years old"), T0.minusSeconds(secondsBefore))

        listOf(121L, 120, 61, 60, 1, 0).map { means("Alex", it) } shouldBe
            listOf(false, false, false, false, false, true)
        listOf(121L, 120, 61, 60, 1, 0).map { means("Paul", it) } shouldBe
            listOf(false, false, false, true, true, false)
        listOf(121L, 120, 61, 60, 1, 0).map { means("P4ul", it) } shouldBe
            listOf(false, true, true, false, false, false)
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

        steve.replaceIn(held, T0, "erased-\$1") shouldBe
            mapOf(
                "command" to "op erased-\$1 and Steve_10",
                "display.chatPrefix" to "nothing \u2192 [erased-\$1]",
                "roleId" to "viewer \u2192 admin",
                "linkedUser" to "erased-\$1",
            )
        steve.areIn(mapOf("roleId" to "viewer \u2192 admin"), T0) shouldBe false
    }
}
