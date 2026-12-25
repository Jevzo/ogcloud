package io.ogwars.cloud.controller.imports

import io.kotest.matchers.longs.shouldBeInRange
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ZipDirectoryTest {
    @TempDir
    private lateinit var folder: Path

    @Test
    fun `the directory's size is known without reading it`() {
        val comment = "x".repeat(COMMENT)

        announced(zip(entries = 3, comment)) shouldBeInRange 3L * COMMENT..3L * (COMMENT + 100)
        announced("no zip at all".toByteArray()) shouldBe 0
        announced(ByteArray(0)) shouldBe 0
    }

    @Test
    fun `a size in the zip64 record counts, whatever the plain one says`() {
        val huge = 5_000_000_000
        val record = buffer(56).putInt(0, 0x06064b50).putLong(40, huge)
        val locator = buffer(20).putInt(0, 0x07064b50).putLong(8, 0)
        val end = buffer(22).putInt(0, 0x06054b50).putInt(12, 7)

        announced(record.array() + locator.array() + end.array()) shouldBe huge
        // A locator that points past the end of the file belongs to no zip.
        announced(locator.putLong(8, 1_000_000).array() + end.array()) shouldBe 7
    }

    @Test
    fun `an end record inside another one's comment counts too`() {
        val hidden = buffer(22).putInt(0, 0x06054b50).putInt(12, 9_000)
        val end = buffer(22).putInt(0, 0x06054b50).putInt(12, 7).putShort(20, 22)

        announced(end.array() + hidden.array()) shouldBe 9_000
    }

    private fun announced(content: ByteArray) =
        ZipDirectory.announcedBytes(Files.write(folder.resolve("pack.zip"), content))

    private fun buffer(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    private fun zip(
        entries: Int,
        comment: String,
    ): ByteArray =
        ByteArrayOutputStream()
            .also { out ->
                ZipOutputStream(out).use { zip ->
                    repeat(entries) { zip.putNextEntry(ZipEntry("$it").apply { this.comment = comment }) }
                }
            }.toByteArray()

    private companion object {
        const val COMMENT = 60_000
    }
}
