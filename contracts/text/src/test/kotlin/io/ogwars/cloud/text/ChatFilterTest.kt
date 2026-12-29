package io.ogwars.cloud.text

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class ChatFilterTest {
    private val words = ChatFilter.Words(listOf("idiot", "ass", "Arschloch", "go away", "hack*", "*bot", "88"))
    private val links = ChatFilter.Links(listOf("ogcloud.dev", "youtube.com"))

    private fun found(
        filter: ChatFilter,
        text: String,
    ) = filter.find(text)?.part

    @ParameterizedTest
    @ValueSource(
        strings = [
            "you idiot",
            "IDIOT!",
            "idiooooot",
            "1d10t",
            "iDi0t",
            "i d i o t",
            "i.d.i.o.t",
            "ïdíöt",
            "іdiоt",
            "ｉｄｉｏｔ",
            "id\u200Biot",
            "\uD835\uDCF2\uD835\uDCED\uD835\uDCF2\uD835\uDCF8\uD835\uDCFD",
        ],
    )
    fun `a word is found however it is written`(text: String) {
        found(words, text) shouldBe "idiot"
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "idiotic is another word",
            "a class of its own",
            "as so often",
            "has a ssd",
            "I paid 455 coins",
            "188 of 881",
            "a shack in the woods",
            "",
        ],
    )
    fun `what only looks like one passes`(text: String) {
        found(words, text) shouldBe null
    }

    @Test
    fun `double letters, phrases, open ends and numbers`() {
        found(words, "what an a\$\$") shouldBe "ass"
        found(words, "asssss") shouldBe "ass"
        found(words, "Go   awaaay") shouldBe "go away"
        found(words, "go, away") shouldBe "go away"
        found(words, "goaway") shouldBe null
        found(words, "who is hacking here") shouldBe "hack*"
        found(words, "nice aimbot") shouldBe "*bot"
        found(words, "nice aimbots") shouldBe null
        found(words, "88") shouldBe "88"
        found(ChatFilter.Words(emptyList()), "idiot") shouldBe null
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "join play.example.net now",
            "https://example.museum",
            "example.museum/shop",
            "www.example.museum",
            "Example.COM",
            "example (dot) com",
            "example[.]com",
            "10.0.0.7:25565",
            "évil-server.gg",
            "play.example.fun",
        ],
    )
    fun `addresses are found`(text: String) {
        (links.find(text) != null) shouldBe true
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "see ogcloud.dev and docs.ogcloud.dev/install",
            "https://www.youtube.com/watch?v=1",
            "we run 1.20.4 and 1.8.8",
            "wait.what is that",
            "stop it.me too",
            "I died...again",
            "server.properties",
            "no idea.",
        ],
    )
    fun `what is no address, or an allowed one, passes`(text: String) {
        links.find(text) shouldBe null
    }

    @Test
    fun `a word that could never be found, or would be everywhere, is refused`() {
        listOf("", " ", "*", "...", " idiot", "a$$", "i*t", "x".repeat(33)).forEach { word ->
            shouldThrow<IllegalArgumentException> { ChatFilter.Words(listOf(word)) }
        }
        found(ChatFilter.Words(listOf("x".repeat(32))), "x ".repeat(32)) shouldBe "x".repeat(32)
    }

    @Test
    fun `an address that only ends like an allowed one is found`() {
        found(links, "notogcloud.dev") shouldBe "notogcloud.dev"
        found(links, "ogcloud.dev.evil.com") shouldBe "ogcloud.dev.evil.com"
    }

    @Test
    fun `capitals count only in longer messages`() {
        val capitals = ChatFilter.Capitals(percent = 70, letters = 10)

        capitals.find("WHY DOES THIS LAG") shouldBe ChatFilter.Found()
        capitals.find("GG WP") shouldBe null
        capitals.find("TestoThorsten joined THE GAME") shouldBe null
        capitals.find("123 456 789 !!! ??? 10") shouldBe null
    }

    @Test
    fun `two messages say the same whatever is between their letters`() {
        ChatFilter.gist("Join my plot!!") shouldBe ChatFilter.gist("join  my ploooot")
        ChatFilter.gist("Join my plot") shouldBe "joinmyplot"
        ChatFilter.gist("gg") shouldBe null
        ChatFilter.gist("!!!!!!") shouldBe null
    }

    @Test
    fun `no text of a full book keeps a server busy, whatever is in it`() {
        val many = ChatFilter.Words(List(1_000) { "li${it.toString(BASE)} all ${(it * 7).toString(BASE)}st" } + "ill")
        val books =
            listOf("word after word, and a55 after 4ss without an end ", "|!", "|", "| ", "a.", "a-", " ", "( ", "1.")
                .map { it.repeat(BOOK / it.length) }

        val started = System.nanoTime()
        books.forEach { book ->
            many.find(book) shouldBe null
            links.find(book) shouldBe null
            ChatFilter.gist(book)
        }
        (System.nanoTime() - started) / NANOS_PER_MS shouldBeLessThan 5_000
    }

    private companion object {
        const val BASE = 36
        const val NANOS_PER_MS = 1_000_000L

        /** A hundred pages. */
        const val BOOK = 102_400
    }
}
