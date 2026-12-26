package io.ogwars.cloud.storage

import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.store.InMemoryObjectStore
import io.ogwars.cloud.domain.template.TemplateObjects
import io.ogwars.cloud.domain.template.TemplateSource
import io.ogwars.cloud.domain.template.TemplateVersion
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.zip.GZIPInputStream

class SavedTemplatesTest {
    private val smp = GroupId("smp")
    private val objects = InMemoryObjectStore()
    private val templates = SavedTemplates(objects)
    private val files =
        mapOf(
            "eula.txt" to "",
            "server.properties" to "motd=Hi",
            "world/level.dat" to "a level that takes more than one part",
            "world/region/größe.mca" to "x",
            "zzz" to "",
        )

    @Test
    fun `an archive holds the files the parts make, and the empty directories`() {
        val saved = objects.saveInParts(smp, files, emptyDirectories = listOf("plugins/empty"))

        val entries = mutableMapOf<String, String?>()
        TarArchiveInputStream(GZIPInputStream(archive(saved).inputStream())).use { tar ->
            generateSequence { tar.nextEntry }.forEach { entry ->
                entries[entry.name] = if (entry.isDirectory) null else tar.readAllBytes().decodeToString()
            }
        }

        entries shouldBe files + ("plugins/empty/" to null)
    }

    @Test
    fun `a server without files makes an empty archive`() {
        val saved = objects.saveInParts(smp, emptyMap())

        TarArchiveInputStream(GZIPInputStream(archive(saved).inputStream())).use { it.nextEntry shouldBe null }
    }

    @Test
    fun `a list with another hash is refused`() {
        val saved = objects.saveInParts(smp, files)

        shouldThrow<IllegalArgumentException> { templates.read(saved.objectKey, "a".repeat(64)) }
        templates
            .read(
                saved.objectKey,
                saved.sha256,
            ).entries()
            .filterIsInstance<SavedFile>()
            .map { it.path }
            .toList() shouldBe
            files.keys.toList()
    }

    // A gzip that ends as it should looks like a whole archive to whoever downloads it.
    @Test
    fun `a part that is not what its name says leaves the archive without its end`() {
        val saved = objects.saveInParts(smp, files)
        objects.objects[saved.parts[1]] = objects.objects.getValue(saved.parts[0])
        val target = Target()

        shouldThrow<IOException> { templates.writeArchive(version(saved), target) }

        target.closed shouldBe false
        shouldThrow<EOFException> { GZIPInputStream(target.toByteArray().inputStream()).readAllBytes() }
    }

    @Test
    fun `nothing is sent of a version whose list or first part is no good`() {
        val outside = objects.saveInParts(smp, files + ("zzz/../../x" to ""))
        val withoutPart = objects.saveInParts(smp, files)
        objects.delete(withoutPart.parts[0])
        val target = Target()

        shouldThrow<NoSuchElementException> { templates.writeArchive(version(withoutPart), target) }
        shouldThrow<IllegalArgumentException> { templates.writeArchive(version(outside), target) }

        target.size() shouldBe 0
    }

    @Test
    fun `the parts a group lacks are counted, whatever else is stored`() {
        val saved = objects.saveInParts(smp, files)
        objects.saveInParts(GroupId("smp-2"), files)
        objects.upload("template-parts/smp/no-part", "x".byteInputStream())
        val named = templates.listAt(saved.objectKey).summary().parts
        templates.missingParts(smp, named) shouldBe 0

        objects.delete(saved.parts[1])

        templates.missingParts(smp, named) shouldBe 1
        templates.missingParts(smp, emptySet()) shouldBe 0
    }

    @Test
    fun `an object far larger than a part or a list is not read into memory`() {
        val saved = objects.saveInParts(smp, files)
        objects.objects[saved.parts[0]] = ByteArray(5 * 1024 * 1024)
        objects.objects["templates/smp/huge.parts"] = ByteArray(TemplateObjects.MAX_MANIFEST_BYTES + 1)

        shouldThrow<IOException> { archive(saved) }
        shouldThrow<IOException> { templates.read("templates/smp/huge.parts", saved.sha256) }
    }

    private fun archive(saved: SavedInParts): ByteArray =
        ByteArrayOutputStream().also { templates.writeArchive(version(saved), it) }.toByteArray()

    private fun version(saved: SavedInParts) =
        TemplateVersion(
            UUID.randomUUID(),
            smp,
            saved.objectKey,
            saved.sha256,
            1,
            TemplateSource.PUSH,
            Actor.system("test"),
            Instant.EPOCH,
        )

    private class Target : ByteArrayOutputStream() {
        var closed = false

        override fun close() {
            closed = true
        }
    }
}
