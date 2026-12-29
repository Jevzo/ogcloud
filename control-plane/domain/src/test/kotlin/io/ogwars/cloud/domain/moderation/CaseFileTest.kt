package io.ogwars.cloud.domain.moderation

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class CaseFileTest {
    @Test
    fun `a file is what its first bytes say`() {
        mapOf(
            "\u0089PNG\r\n\u001a\n\u0000\u0000" to CaseFileType.PNG,
            "\u00ff\u00d8\u00ff\u00e0\u0000\u0010JFIF" to CaseFileType.JPEG,
            "RIFF\u0001\u0002\u0003\u0004WEBPVP8 " to CaseFileType.WEBP,
            "\u0000\u0000\u0000\u0020ftypisom\u0000\u0000\u0002\u0000" to CaseFileType.MP4,
            "\u001aE\u00df\u00a3\u009fB\u0086\u0081\u0001B\u0082\u0084webm" to CaseFileType.WEBM,
        ).forEach { (head, type) -> typeOf(head) shouldBe type }
    }

    @Test
    fun `what browsers do not show, or run, is not taken`() {
        listOf(
            "",
            "PNG",
            "<svg xmlns=\"http://www.w3.org/2000/svg\">",
            "<html><script>",
            "GIF89a",
            "RIFF\u0001\u0002\u0003\u0004WAVEfmt ",
            "\u0000\u0000\u0000\u0018ftypheic",
            "\u0000\u0000\u0000\u001cftypavif",
            "\u0000\u0000\u0000\u0014ftypqt  ",
            "\u001aE\u00df\u00a3\u00a3B\u0082\u0088matroska",
        ).forEach { typeOf(it) shouldBe null }
    }

    @Test
    fun `a name is one line that somebody can read`() {
        CaseFile.requireValidName("Bildschirmfoto 2026-12-29 um 10.02.png")

        listOf(" ", "a\nb.png", "x".repeat(201)).forEach {
            shouldThrow<IllegalArgumentException> { CaseFile.requireValidName(it) }
        }
    }

    private fun typeOf(head: String) = CaseFileType.of(head.toByteArray(Charsets.ISO_8859_1))
}
