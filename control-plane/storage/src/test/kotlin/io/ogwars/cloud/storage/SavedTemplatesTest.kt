package io.ogwars.cloud.storage

import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.store.InMemoryObjectStore
import io.ogwars.cloud.domain.template.TemplateSource
import io.ogwars.cloud.domain.template.TemplateVersion
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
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
        templates.read(saved.objectKey, saved.sha256).files.map { it.path } shouldBe files.keys.toList()
    }

    @Test
    fun `a part that is not what its name says ends the archive`() {
        val saved = objects.saveInParts(smp, files)
        objects.objects[saved.parts[1]] = objects.objects.getValue(saved.parts[0])

        shouldThrow<IOException> { archive(saved) }
    }

    @Test
    fun `an object far larger than a part or a list is not read into memory`() {
        val saved = objects.saveInParts(smp, files)
        objects.objects[saved.parts[0]] = ByteArray(5 * 1024 * 1024)
        objects.objects["templates/smp/huge.parts"] = ByteArray(33 * 1024 * 1024)

        shouldThrow<IOException> { archive(saved) }
        shouldThrow<IOException> { templates.read("templates/smp/huge.parts", saved.sha256) }
    }

    private fun archive(saved: SavedInParts): ByteArray {
        val version =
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
        return ByteArrayOutputStream().also { templates.writeArchive(version, it) }.toByteArray()
    }
}
