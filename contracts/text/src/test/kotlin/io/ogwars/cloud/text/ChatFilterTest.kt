package io.ogwars.cloud.text

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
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
            "ɪᴅɪᴏᴛ",
            "ІDІОТ",
            "idioт",
            "įđįøț",
            "🅸🅳🅸🅾🆃",
            "🇮 🇩 🇮 🇴 🇹",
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
            "is the 1.8.8 server on",
            "it costs 1,88 or 88.5 coins",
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
        found(words, "no. 88.") shouldBe "88"
        found(ChatFilter.Words(listOf("scheiße")), "SCHEISSE") shouldBe "scheiße"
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
            "play.example.lol",
            "example。com",
            "exаmple.com",
            "discord.gg/abc",
            "coolserver.gg",
            "10(dot)0(dot)0(dot)7",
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
            "ez.gg wp.gg",
            "no.no.no",
            "one.by.one",
            "z.B.Paper/Spigot, e.g.be careful",
            "ja.nein/vielleicht, ok.score:5",
            "v2.2.5.143",
            "net.minecraft.server",
        ],
    )
    fun `what is no address, or an allowed one, passes`(text: String) {
        links.find(text) shouldBe null
    }

    @Test
    fun `a word that could never be found, or would be everywhere, is refused`() {
        listOf("", " ", "*", "...", " idiot", "a$$", "i*t", "x".repeat(33), "ﬄ".repeat(30)).forEach { word ->
            shouldThrow<IllegalArgumentException> { ChatFilter.Words(listOf(word)) }
        }
        found(ChatFilter.Words(listOf("x".repeat(32))), "x ".repeat(32)) shouldBe "x".repeat(32)
    }

    @Test
    fun `the published pattern admits the words that can be listed`() {
        val pattern = Regex(ChatFilter.Words.PATTERN)

        listOf("a$$", "f*ck", "idiot!", "@everyone", "c++", "a|b", "*").forEach { word ->
            pattern.matches(word) shouldBe false
            shouldThrow<IllegalArgumentException> { ChatFilter.Words(listOf(word)) }
        }
        listOf("hack*", "*bot", "go away", "#1", "über").forEach { word ->
            pattern.matches(word) shouldBe true
            ChatFilter.Words(listOf(word))
        }
    }

    @Test
    fun `an address that only ends like an allowed one is found`() {
        found(links, "notogcloud.dev") shouldBe "notogcloud.dev"
        found(links, "ogcloud.dev.evil.com") shouldBe "ogcloud.dev.evil.com"
        found(links, "ogclоud.dev") shouldBe "ogclоud.dev"
    }

    @Test
    fun `an allowed address passes as it is spelt, whatever stands in it`() {
        val bakery = ChatFilter.Links(listOf("bäckerei.de"))

        listOf("bäckerei.de", "BÄCKEREI.DE", "www.ba\u0308ckerei.de/brot", "bäckerei (dot) de").forEach {
            found(bakery, it) shouldBe null
        }
        found(bakery, "backerei.de") shouldBe "backerei.de"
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
        gist("Join my plot!!") shouldBe gist("join  my ploooot")
        gist("Join my plot") shouldBe "joinmyplot"
        gist("gg") shouldBe null
        gist("!!!!!!") shouldBe null
    }

    @Test
    fun `another number is another message`() {
        listOf("sells for 100", "sells for 1000", "sells for 10.0", "sells for -100", "sells for 1 00")
            .map(::gist)
            .distinct()
            .size shouldBe 5
        gist("sells for 100!") shouldBe gist("SELLS for: 100")
    }

    @Test
    fun `no character makes a text much longer`() {
        val book = "\uFDFA\u3300⑽½한".repeat(100)
        Written(book).plain.length shouldBeLessThan book.length * Written.LONGEST_FOLD + 1
    }

    @Test
    @Timeout(30)
    fun `no text of a full book keeps a server busy, whatever is in it`() {
        val many = ChatFilter.Words(List(1_000) { "li${it.toString(BASE)} all ${(it * 7).toString(BASE)}st" } + "ill")
        val books =
            listOf(
                "word after word, and a55 after 4ss without an end ",
                "|!",
                "|",
                "| ",
                "a.",
                "a-",
                " ",
                "( ",
                "1.",
                "\uFDFA",
            ).map { Written(it.repeat(BOOK / it.length)) }

        books.forEach { book ->
            many.find(book) shouldBe null
            links.find(book) shouldBe null
            ChatFilter.gist(book)
        }
    }

    private fun gist(text: String) = ChatFilter.gist(Written(text))

    private companion object {
        const val BASE = 36

        /** A hundred pages. */
        const val BOOK = 102_400
    }
}
