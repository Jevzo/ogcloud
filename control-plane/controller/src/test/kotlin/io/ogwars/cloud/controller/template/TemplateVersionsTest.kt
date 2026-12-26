package io.ogwars.cloud.controller.template

import io.ogwars.cloud.contracts.internal.v1.ActiveTemplate
import io.ogwars.cloud.controller.TestValkey
import io.ogwars.cloud.controller.lifecycle.LifecycleFixture
import io.ogwars.cloud.controller.lifecycle.PodEnd
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.store.InMemoryObjectStore
import io.ogwars.cloud.domain.store.ReadModelKind
import io.ogwars.cloud.domain.template.TemplateSource
import io.ogwars.cloud.livestate.ValkeyReadModelStore
import io.ogwars.cloud.storage.saveInParts
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.util.UUID

class TemplateVersionsTest {
    private val smp = group(GroupType.STATIC, id = "smp")
    private val bedwars = group(id = "bedwars")
    private val f = LifecycleFixture(listOf(smp, bedwars))
    private val store = InMemoryTemplateVersionStore()
    private val objects = InMemoryObjectStore()
    private val readModels = ValkeyReadModelStore(TestValkey.connection)
    private val versions =
        TemplateVersions(
            f.servers,
            f.groupStore,
            store,
            readModels,
            f.unsaved,
            objects,
            f.pods,
            { UUID.randomUUID() },
            f.clock,
        )

    @Test
    fun `a STATIC server's push becomes the group's active template`() {
        val server = f.request(smp)
        val key = uploaded("smp")

        val registered = versions.register(server, key, SHA, SIZE)

        registered.promoted shouldBe true
        f.groupStore
            .find(smp.id)
            ?.value
            ?.activeTemplateVersionId shouldBe registered.id
        ActiveTemplate.parseFrom(readModels.get(ReadModelKind.ACTIVE_TEMPLATE, "smp")).objectKey shouldBe key
    }

    // The push of a stopping world must win over an admin's save in the same moment, and lose nothing of it (D-0123).
    @Test
    fun `a push whose group is edited in the same moment is still promoted, and the edit stays`() {
        val server = f.request(smp)
        f.groupStore.beforeUpdate = { f.groupStore.update(0, smp.copy(maintenance = true)) }

        val registered = versions.register(server, uploaded("smp"), SHA, SIZE)

        registered.promoted shouldBe true
        f.groupStore.find(smp.id)?.value shouldBe smp.copy(maintenance = true, activeTemplateVersionId = registered.id)
    }

    @Test
    fun `a push on shutdown counts after the server's record ended, as long as its pod exists`() {
        val server = f.request(smp)
        f.lifecycle.podEnded(server, PodEnd.STOPPED, "server container exited")
        f.pods.podGroups[server] = smp.id

        versions.register(server, uploaded("smp"), SHA, SIZE).promoted shouldBe true
    }

    @Test
    fun `a push makes up for a save that failed`() {
        val server = f.request(smp)
        f.unsaved.mark(smp.id, UUID.randomUUID())
        val key = uploaded("smp")

        versions.register(server, key, SHA, SIZE)

        f.unsaved.isMarked(smp.id) shouldBe false
    }

    @Test
    fun `a retried registration returns the first version`() {
        val server = f.request(bedwars)
        val key = uploaded("bedwars")

        val first = versions.register(server, key, SHA, SIZE)

        versions.register(server, key, SHA, SIZE).id shouldBe first.id
        store.findByGroup(bedwars.id).size shouldBe 1
    }

    @Test
    fun `a retry promotes a push whose first registration broke off before that`() {
        val server = f.request(smp)
        val key = uploaded("smp")
        val first = versions.register(server, key, SHA, SIZE)
        f.groupStore.update(1, smp)

        versions.register(server, key, SHA, SIZE) shouldBe RegisteredVersion(first.id, promoted = true)

        f.groupStore
            .find(smp.id)
            ?.value
            ?.activeTemplateVersionId shouldBe first.id
    }

    @Test
    fun `a DYNAMIC push waits for an explicit promote`() {
        val server = f.request(bedwars)

        val archive = uploaded("bedwars")
        val registered = versions.register(server, archive, SHA, SIZE)

        registered.promoted shouldBe false
        readModels.get(ReadModelKind.ACTIVE_TEMPLATE, "bedwars") shouldBe null
        versions.promote(bedwars.id, registered.id)
        ActiveTemplate.parseFrom(readModels.get(ReadModelKind.ACTIVE_TEMPLATE, "bedwars")).objectKey shouldBe archive
    }

    @Test
    fun `a save in parts counts with the size of its files, and as what its list says`() {
        val server = f.request(smp)
        val pushed = objects.saveInParts(smp.id, WORLD)
        val background = objects.saveInParts(smp.id, WORLD + ("ops.json" to "[]"), background = true)

        val first = versions.register(server, pushed.objectKey, pushed.sha256, pushed.listBytes)
        val second = versions.register(server, background.objectKey, background.sha256, background.listBytes)

        store.find(first.id)?.let { it.sizeBytes to it.source } shouldBe (WORLD_SIZE to TemplateSource.PUSH)
        store.find(second.id)?.let { it.sizeBytes to it.source } shouldBe (WORLD_SIZE + 2 to TemplateSource.BACKGROUND)
        second.promoted shouldBe true
        ActiveTemplate.parseFrom(readModels.get(ReadModelKind.ACTIVE_TEMPLATE, "smp")) shouldBe
            ActiveTemplate
                .newBuilder()
                .setGroupId("smp")
                .setObjectKey(background.objectKey)
                .setSha256(background.sha256)
                .build()
    }

    @Test
    fun `a save whose part went in a cleanup just before is refused, so that the agent sends it again`() {
        val server = f.request(smp)
        val save = objects.saveInParts(smp.id, WORLD)
        store.beforeExclusively = { objects.delete(save.parts[1]) }

        shouldThrow<PartsMissingException> {
            versions.register(server, save.objectKey, save.sha256, save.listBytes)
        }.message shouldBe "1 parts of ${save.objectKey} are not stored"

        store.findByGroup(smp.id) shouldBe emptyList()
    }

    @Test
    fun `a list that is another one, or that no server can be made of, is refused`() {
        val server = f.request(smp)
        val save = objects.saveInParts(smp.id, WORLD)
        val outside = objects.saveInParts(smp.id, mapOf("../../etc/passwd" to "root"))

        shouldThrow<IllegalArgumentException> { versions.register(server, save.objectKey, SHA, save.listBytes) }
        shouldThrow<IllegalArgumentException> {
            versions.register(server, outside.objectKey, outside.sha256, outside.listBytes)
        }

        store.findByGroup(smp.id) shouldBe emptyList()
    }

    @Test
    fun `a group without a template still has a read model, without an object key`() {
        versions.publishActive(bedwars)

        val model = ActiveTemplate.parseFrom(readModels.get(ReadModelKind.ACTIVE_TEMPLATE, "bedwars"))
        model.groupId shouldBe "bedwars"
        model.objectKey shouldBe ""
    }

    @Test
    fun `uploads outside the group's names, empty ones and unknown servers are refused`() {
        val server = f.request(bedwars)

        shouldThrow<IllegalArgumentException> { versions.register(server, key("smp"), SHA, 1) }
        shouldThrow<IllegalArgumentException> {
            versions.register(server, "templates/bedwars/../smp/${UUID.randomUUID()}.tar.gz", SHA, 1)
        }
        shouldThrow<IllegalArgumentException> { versions.register(server, key("bedwars"), SHA, 0) }
        shouldThrow<IllegalArgumentException> { versions.register(server, uploaded("bedwars"), "not-a-hash", SIZE) }
        shouldThrow<NoSuchElementException> { versions.register(UUID.randomUUID(), key("bedwars"), SHA, 1) }
    }

    @Test
    fun `a registration without its upload, or with another size, is refused`() {
        val server = f.request(smp)

        shouldThrow<IllegalArgumentException> { versions.register(server, key("smp"), SHA, SIZE) }
        shouldThrow<IllegalArgumentException> { versions.register(server, uploaded("smp"), SHA, SIZE + 1) }

        store.findByGroup(smp.id) shouldBe emptyList()
    }

    private fun uploaded(group: String) = key(group).also { objects.upload(it, ByteArray(SIZE.toInt()).inputStream()) }

    private fun key(group: String) = "templates/$group/${UUID.randomUUID()}.tar.gz"

    private companion object {
        val SHA = "a".repeat(64)
        const val SIZE = 16L
        val WORLD = mapOf("server.properties" to "motd=Hi", "world/level.dat" to "a level of some length")
        val WORLD_SIZE = WORLD.values.sumOf { it.length }.toLong()
    }
}
