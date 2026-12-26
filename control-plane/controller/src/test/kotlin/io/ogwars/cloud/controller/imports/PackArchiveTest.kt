package io.ogwars.cloud.controller.imports

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream

class PackArchiveTest {
    private val files =
        mapOf(
            "config/a.toml" to "a = 1",
            "mods/${"very-long-name-".repeat(20)}.jar" to "jar",
            "config/größe.json" to "{}",
        )

    @Test
    fun `holds the files as plain readable entries, long and foreign names included`() {
        val entries = mutableMapOf<String, String>()
        TarArchiveInputStream(GZIPInputStream(ByteArrayInputStream(archive()))).use { tar ->
            generateSequence { tar.nextEntry }.forEach { entry ->
                entry.isFile shouldBe true
                entry.mode and 0b111_111_111 shouldBe 0b110_100_100
                entries[entry.name] = tar.readAllBytes().decodeToString()
            }
        }

        entries shouldBe files
    }

    @Test
    fun `nothing in it depends on when or by whom it is written`() {
        TarArchiveInputStream(GZIPInputStream(archive().inputStream())).use { tar ->
            generateSequence { tar.nextEntry }.forEach { entry ->
                entry.lastModifiedDate.time shouldBe 0L
                listOf(entry.longUserId, entry.longGroupId) shouldBe listOf(0L, 0L)
                listOf(entry.userName, entry.groupName) shouldBe listOf("", "")
            }
        }
        archive().toList() shouldContainExactly archive().toList()
    }

    private fun archive(): ByteArray =
        ByteArrayOutputStream()
            .also { out ->
                PackArchive(out).use { archive ->
                    files.forEach { (path, content) ->
                        archive.add(path, content.toByteArray().size.toLong(), content.byteInputStream())
                    }
                }
            }.toByteArray()
}
