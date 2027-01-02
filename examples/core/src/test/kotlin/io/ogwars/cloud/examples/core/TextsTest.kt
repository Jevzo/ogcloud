package io.ogwars.cloud.examples.core

import io.ogwars.cloud.examples.core.text.Texts
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.minimessage.MiniMessage
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

class TextsTest {
    private val mini = MiniMessage.miniMessage()

    @Test
    fun `a new folder gets the shipped texts, and what somebody changed there counts`(
        @TempDir folder: Path,
    ) {
        mini.serialize(Texts.read(folder, javaClass).line("hello", "player" to "Steve")) shouldBe
            "<gray>» <yellow>Hello Steve"
        val file = folder.resolve("messages.properties")
        file.writeText("hello = <red>Hi <player>\n")
        val texts = Texts.read(folder, javaClass)
        mini.serialize(texts.of("hello", "player" to "Steve")) shouldBe "<red>Hi Steve"
        texts.lines("two").map(mini::serialize) shouldBe listOf("One", "Two")
        file.readText() shouldBe "hello = <red>Hi <player>\n"
        shouldThrow<IllegalArgumentException> { texts.of("nothing") }
    }

    @Test
    fun `what a player writes stays plain, a component stays as it is`(
        @TempDir folder: Path,
    ) {
        val texts = Texts.read(folder, javaClass)
        mini.serialize(texts.of("hello", "player" to "<red>Steve")) shouldBe "<yellow>Hello \\<red>Steve"
        mini.serialize(texts.of("hello", "player" to text("Steve", NamedTextColor.RED))) shouldBe
            "<yellow>Hello <red>Steve"
    }
}
