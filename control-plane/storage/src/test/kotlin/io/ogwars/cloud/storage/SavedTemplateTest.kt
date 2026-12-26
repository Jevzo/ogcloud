package io.ogwars.cloud.storage

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class SavedTemplateTest {
    private val written =
        javaClass.getResourceAsStream("/template-manifest.binpb").shouldNotBeNull().use { it.readAllBytes() }

    private val sample = SavedTemplate.parse(written)

    // data-plane/pkg/templateparts writes this file.
    @Test
    fun `a list an agent wrote is read as it meant it`() {
        sample.files.map { it.path to it.sizeBytes } shouldBe
            listOf(
                "eula.txt" to 0L,
                "server.properties" to 5L,
                "world/level.dat" to 7L,
                "world/region/r.0.0.mca" to 11L,
            )
        sample.parts.map { it.sizeBytes } shouldBe listOf(12, 8, 3)
        sample.parts.first().sha256 shouldBe "ca978112ca1bbdcafac231b39a23dc4da786eff8147c4e72b9807785afee48bb"
        sample.emptyDirectories shouldBe listOf("plugins/empty")
        sample.background shouldBe true
        sample.sizeBytes shouldBe 23
    }

    @Test
    fun `a list no server can be made of is refused`() {
        val refused =
            mapOf<String, () -> SavedTemplate>(
                "a path out of the directory" to { withFile("../eula.txt") },
                "an absolute path" to { withFile("/etc/passwd") },
                "a path with an empty name" to { withFile("world//level.dat") },
                "no path" to { withFile("") },
                "OgCloud's own directory" to { withFile(".ogcloud/saved") },
                "the same file twice" to { withFile("world/level.dat") },
                "a file in a file" to { withFile("server.properties/x") },
                "a directory that is a file" to { sample.copy(emptyDirectories = listOf("eula.txt")) },
                "a directory in a file" to { sample.copy(emptyDirectories = listOf("eula.txt/x/y")) },
                "a directory out of the directory" to { sample.copy(emptyDirectories = listOf("a/../..")) },
                "parts shorter than the files" to { withLastPart(2) },
                "parts longer than the files" to { withLastPart(4) },
                "an empty part" to { sample.copy(parts = sample.parts + sample.parts[0].copy(sizeBytes = 0)) },
                "an oversized part" to {
                    sample.copy(
                        files = listOf(SavedFile("a", OVERSIZED)),
                        parts = listOf(SavedPart("a", OVERSIZED.toInt())),
                    )
                },
                "a file without an end" to { sample.copy(files = sample.files + SavedFile("more", -1)) },
                "no list at all" to { SavedTemplate.parse("not a list".toByteArray()) },
            )

        refused.forEach { (why, make) -> withClue(why) { shouldThrow<IllegalArgumentException> { make() } } }
    }

    private fun withFile(path: String) =
        sample.copy(
            files =
                listOf(sample.files[0].copy(path = path)) + sample.files.drop(1),
        )

    private fun withLastPart(sizeBytes: Int) =
        sample.copy(parts = sample.parts.dropLast(1) + sample.parts.last().copy(sizeBytes = sizeBytes))

    private companion object {
        const val OVERSIZED = 5L * 1024 * 1024
    }
}
