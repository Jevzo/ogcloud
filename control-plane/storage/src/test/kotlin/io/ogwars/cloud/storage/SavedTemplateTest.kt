package io.ogwars.cloud.storage

import io.ogwars.cloud.contracts.internal.v1.TemplateFile
import io.ogwars.cloud.contracts.internal.v1.TemplateManifest
import io.ogwars.cloud.contracts.internal.v1.TemplatePart
import io.ogwars.cloud.domain.template.TemplateObjects
import com.google.protobuf.ByteString
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

class SavedTemplateTest {
    // data-plane/pkg/templateparts writes this file.
    private val written =
        javaClass.getResourceAsStream("/template-manifest.binpb").shouldNotBeNull().use { it.readAllBytes() }

    private val sample = TemplateManifest.parseFrom(written)

    @Test
    fun `a list an agent wrote is read as it meant it`() {
        val saved = SavedTemplate(gzip(written))

        val entries = saved.entries().toList()
        entries.filterIsInstance<SavedFile>().map { it.path to it.sizeBytes } shouldBe
            listOf(
                "eula.txt" to 0L,
                "server.properties" to 5L,
                "world/level.dat" to 7L,
                "world/region/r.0.0.mca" to 11L,
            )
        val parts = entries.filterIsInstance<SavedPart>()
        parts.map { it.sizeBytes } shouldBe listOf(12, 8, 3)
        parts.first().sum.toString() shouldBe "ca978112ca1bbdcafac231b39a23dc4da786eff8147c4e72b9807785afee48bb"
        entries.filterIsInstance<SavedDirectory>() shouldBe listOf(SavedDirectory("plugins/empty"))
        val summary = saved.summary()
        summary.background shouldBe true
        summary.sizeBytes shouldBe 23
        summary.parts shouldBe parts.map { it.sum }.toSet()
    }

    @Test
    fun `a list no server can be made of is refused`() {
        val refused =
            mapOf(
                "a path out of the directory" to withFile("../eula.txt"),
                "an absolute path" to withFile("/etc/passwd"),
                "a path with an empty name" to withFile("world//level.dat"),
                "no path" to withFile(""),
                "a path without an end" to withFile("a/".repeat(TemplateObjects.MAX_PATH_BYTES / 2) + "a"),
                "OgCloud's own directory" to withFile(".ogcloud/saved"),
                "a directory out of the directory" to change { addEmptyDirectories("a/../..") },
                "a directory that is no text" to written + byteArrayOf(0x1a, 1, -1),
                "parts shorter than the files" to withLastPart(2),
                "parts longer than the files" to withLastPart(4),
                "an empty part" to change { addParts(getParts(0).toBuilder().setSizeBytes(0)) },
                "an oversized part" to
                    change {
                        clearFiles().addFiles(TemplateFile.newBuilder().setPath("a").setSizeBytes(OVERSIZED))
                        clearParts().addParts(sample.getParts(0).toBuilder().setSizeBytes(OVERSIZED.toInt()))
                    },
                "a part with half a name" to
                    change { setParts(0, getParts(0).toBuilder().setSha256(ByteString.fromHex("ab"))) },
                "a file without an end" to
                    change { addFiles(TemplateFile.newBuilder().setPath("more").setSizeBytes(-1)) },
                "sizes that run over" to
                    change {
                        repeat(4) { addFiles(TemplateFile.newBuilder().setPath("f$it").setSizeBytes(1L shl 62)) }
                    },
                "a field nobody knows" to written + byteArrayOf(0x28, 1),
                "a name that is longer than the list" to byteArrayOf(0x0a, -1, -1, -1, -1, 0x07),
                "half a list" to written.copyOf(written.size - 3),
                "no list at all" to "not a list".toByteArray(),
            )

        refused.forEach { (why, list) ->
            withClue(why) { shouldThrow<IllegalArgumentException> { SavedTemplate(gzip(list)).summary() } }
        }
        val packed = gzip(written)
        mapOf(
            "not even packed" to "not a list".toByteArray(),
            "nothing" to ByteArray(0),
            "a damaged end" to packed.copyOf().also { it[it.size - 1]++ },
            "a lost end" to packed.copyOf(packed.size - 1),
            "something behind the list" to packed + "garbage".toByteArray(),
            "nothing but zeros behind the list" to packed + ByteArray(30),
            "another list behind the list" to packed + packed,
        ).forEach { (why, stored) ->
            withClue(why) { shouldThrow<IllegalArgumentException> { SavedTemplate(stored).summary() } }
        }
    }

    // Any plugin may upload one, and a few megabytes of them unpack to gigabytes.
    @Test
    fun `a list made to fill the memory ends early`() {
        val part = TemplatePart.newBuilder().setSha256(ByteString.copyFrom(ByteArray(32))).setSizeBytes(1)
        val tooMany = manyTimes(TemplateManifest.newBuilder().addParts(part).build(), TemplateObjects.MAX_PARTS + 1)
        // 4,096 bytes each, so that the limit lies between two of them.
        val directory = TemplateManifest.newBuilder().addEmptyDirectories("a".repeat(4093)).build()
        val tooLarge =
            manyTimes(directory, TemplateObjects.MAX_UNPACKED_MANIFEST_BYTES / directory.serializedSize + 1)

        listOf(tooMany, tooLarge).forEach { list ->
            shouldThrow<IllegalArgumentException> { SavedTemplate(list).entries().forEach { _ -> } }
        }
    }

    private fun withFile(path: String) = change { setFiles(0, getFiles(0).toBuilder().setPath(path)) }

    private fun withLastPart(sizeBytes: Int) =
        change { setParts(partsCount - 1, getParts(partsCount - 1).toBuilder().setSizeBytes(sizeBytes)) }

    private fun change(change: TemplateManifest.Builder.() -> Unit): ByteArray =
        sample
            .toBuilder()
            .apply(change)
            .build()
            .toByteArray()

    /** Messages one after the other read as one that holds what they all hold. */
    private fun manyTimes(
        piece: TemplateManifest,
        times: Int,
    ): ByteArray {
        val content = piece.toByteArray()
        return ByteArrayOutputStream()
            .also { target -> GZIPOutputStream(target).use { packed -> repeat(times) { packed.write(content) } } }
            .toByteArray()
    }

    private fun gzip(content: ByteArray): ByteArray =
        ByteArrayOutputStream().also { target -> GZIPOutputStream(target).use { it.write(content) } }.toByteArray()

    private companion object {
        const val OVERSIZED = 5L * 1024 * 1024
    }
}
