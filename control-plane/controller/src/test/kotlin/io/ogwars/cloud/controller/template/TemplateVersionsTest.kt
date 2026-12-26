package io.ogwars.cloud.controller.template

import io.ogwars.cloud.contracts.internal.v1.ActiveTemplate
import io.ogwars.cloud.controller.TestValkey
import io.ogwars.cloud.controller.kube.PodGateway
import io.ogwars.cloud.controller.kube.PodLabels
import io.ogwars.cloud.controller.kube.PodLayout
import io.ogwars.cloud.controller.lifecycle.LifecycleFixture
import io.ogwars.cloud.controller.lifecycle.PodEnd
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.common.UuidV7Generator
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.InMemoryObjectStore
import io.ogwars.cloud.domain.store.ReadModelKind
import io.ogwars.cloud.domain.template.TemplateKeys
import io.ogwars.cloud.domain.template.TemplateSource
import io.ogwars.cloud.domain.template.TemplateVersion
import io.ogwars.cloud.livestate.ValkeyReadModelStore
import io.ogwars.cloud.storage.saveInParts
import io.fabric8.kubernetes.api.model.Pod
import io.fabric8.kubernetes.api.model.PodBuilder
import io.fabric8.kubernetes.client.KubernetesClientException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.Random
import java.util.UUID

class TemplateVersionsTest {
    private val smp = group(GroupType.STATIC, id = "smp")
    private val bedwars = group(id = "bedwars")
    private val f = LifecycleFixture(listOf(smp, bedwars))
    private val ids = UuidV7Generator(f.clock, Random(1))
    private val store = InMemoryTemplateVersionStore()
    private val objects = InMemoryObjectStore()
    private val readModels = ValkeyReadModelStore(TestValkey.connection)
    private val versions = versionsWith(f.groupStore)

    @Test
    fun `a STATIC server's push becomes the group's active template`() {
        val server = f.request(smp)
        val key = uploaded("smp")

        val registered = versions.register(server, key, SHA, SIZE)

        registered.promoted shouldBe true
        active() shouldBe registered.id
        ActiveTemplate.parseFrom(readModels.get(ReadModelKind.ACTIVE_TEMPLATE, "smp")).objectKey shouldBe key
    }

    // A gateway that hangs may bring a regular save after the one its server made when it stopped (D-0123).
    @Test
    fun `a save that comes late is kept, but its group starts from the newer one`() {
        val server = f.request(smp)
        val background = objects.saveInParts(smp.id, WORLD, background = true, id = nextId())
        val stop = objects.saveInParts(smp.id, WORLD + ("ops.json" to "[]"), id = nextId())
        val newest = versions.register(server, stop.objectKey, stop.sha256, stop.listBytes)
        f.unsaved.mark(smp.id, UUID.randomUUID())

        val registered = versions.register(server, background.objectKey, background.sha256, background.listBytes)

        registered.promoted shouldBe false
        active() shouldBe newest.id
        f.unsaved.isMarked(smp.id) shouldBe true
        store.findByGroup(smp.id).size shouldBe 2
    }

    // The agent stores its list first and says so afterwards; a restore's comparison may find it in between.
    @Test
    fun `a stop's save that was found in storage first still becomes the active one`() {
        val server = f.request(smp)
        val regular = objects.saveInParts(smp.id, WORLD, background = true, id = nextId())
        versions.register(server, regular.objectKey, regular.sha256, regular.listBytes)
        val stop = objects.saveInParts(smp.id, WORLD + ("ops.json" to "[]"), id = nextId())
        val found =
            TemplateVersion(
                nextId(),
                smp.id,
                stop.objectKey,
                stop.sha256,
                1,
                TemplateSource.PUSH,
                RestoredTemplates.FOUND,
                f.clock.instant(),
            ).also(store::add)

        val registered = versions.register(server, stop.objectKey, stop.sha256, stop.listBytes)

        registered shouldBe RegisteredVersion(found.id, promoted = true)
        active() shouldBe found.id
        ActiveTemplate.parseFrom(readModels.get(ReadModelKind.ACTIVE_TEMPLATE, "smp")).objectKey shouldBe
            stop.objectKey
    }

    // Whoever plays on a STATIC server while a template comes in loses it to that server's next save (D-0123).
    @Test
    fun `an uploaded template is no newer save`() {
        val server = f.request(smp)
        val save = objects.saveInParts(smp.id, WORLD, id = nextId())
        f.groupStore.promoteTemplate(smp.id, version(smp.id).id)

        versions.register(server, save.objectKey, save.sha256, save.listBytes).promoted shouldBe true
    }

    @Test
    fun `a group's saves are checked one at a time, whatever a server sends`() {
        val server = f.request(smp)
        val (first, second) = List(2) { objects.saveInParts(smp.id, WORLD + ("number" to "$it")) }
        var refused = 0
        store.beforeExclusively = {
            store.beforeExclusively = {}
            shouldThrow<SaveInProgressException> {
                versions.register(server, second.objectKey, second.sha256, second.listBytes)
            }
            refused++
        }

        versions.register(server, first.objectKey, first.sha256, first.listBytes)
        versions.register(server, second.objectKey, second.sha256, second.listBytes)

        refused shouldBe 1
        store.findByGroup(smp.id).size shouldBe 2
    }

    @Test
    fun `a push on shutdown counts after the server's record ended, as long as its pod exists`() {
        val server = f.request(smp)
        f.lifecycle.podEnded(server, PodEnd.STOPPED, "server container exited")
        f.pods.ofServers[server] = podOf(server)

        versions.register(server, uploaded("smp"), SHA, SIZE).promoted shouldBe true
    }

    @Test
    fun `the last save of a deleted group's server is there when the group is restored`() {
        val server = f.request(smp)
        f.removeGroup(smp.id)

        val saved = versions.register(server, uploaded("smp"), SHA, SIZE)
        f.groupStore.restore(smp.id)

        saved.promoted shouldBe true
        f.groupStore
            .find(smp.id)
            ?.value
            ?.activeTemplateVersionId shouldBe saved.id
    }

    // Four crashes in a row would otherwise push out every version somebody could go back to.
    @Test
    fun `a save after a crash counts like a regular one, the save of a requested stop does not (D-0342)`() {
        val server = f.request(smp)
        val stop = objects.saveInParts(smp.id, WORLD, id = nextId())
        val crash = objects.saveInParts(smp.id, WORLD + ("ops.json" to "[]"), id = nextId())
        f.pods.ofServers[server] =
            podOf(server, endedAt = f.clock.instant(), deletedAt = f.clock.instant().minusSeconds(5))

        val stopped = versions.register(server, stop.objectKey, stop.sha256, stop.listBytes)
        f.pods.ofServers[server] =
            podOf(server, endedAt = f.clock.instant(), deletedAt = f.clock.instant().plusSeconds(1))
        val crashed = versions.register(server, crash.objectKey, crash.sha256, crash.listBytes)

        store.find(stopped.id)?.source shouldBe TemplateSource.PUSH
        store.find(crashed.id)?.source shouldBe TemplateSource.BACKGROUND
        crashed.promoted shouldBe true
        active() shouldBe crashed.id
    }

    @Test
    fun `a save is taken while nobody can say how its server ended`() {
        val server = f.request(smp)
        val save = objects.saveInParts(smp.id, WORLD, id = nextId())
        val silent =
            object : PodGateway by f.pods {
                override fun ofServer(serverId: UUID): Pod? = throw KubernetesClientException("connection refused")
            }

        val saved = versionsWith(f.groupStore, silent).register(server, save.objectKey, save.sha256, save.listBytes)

        saved.promoted shouldBe true
        store.find(saved.id)?.source shouldBe TemplateSource.PUSH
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
    fun `a retry publishes a push whose first registration broke off before that`() {
        val server = f.request(smp)
        val key = uploaded("smp")
        val first = versions.register(server, key, SHA, SIZE)
        readModels.delete(ReadModelKind.ACTIVE_TEMPLATE, "smp")

        versions.register(server, key, SHA, SIZE) shouldBe RegisteredVersion(first.id, promoted = true)

        ActiveTemplate.parseFrom(readModels.get(ReadModelKind.ACTIVE_TEMPLATE, "smp")).objectKey shouldBe key
    }

    @Test
    fun `a DYNAMIC push waits for an explicit promote`() {
        val server = f.request(bedwars)

        val archive = uploaded("bedwars")
        val registered = versions.register(server, archive, SHA, SIZE)

        registered.promoted shouldBe false
        readModels.get(ReadModelKind.ACTIVE_TEMPLATE, "bedwars") shouldBe null
        f.groupStore.promoteTemplate(bedwars.id, registered.id)
        versions.publishActive(bedwars.id)
        ActiveTemplate.parseFrom(readModels.get(ReadModelKind.ACTIVE_TEMPLATE, "bedwars")).objectKey shouldBe archive
    }

    @Test
    fun `a save in parts counts with the size of its files, and as what its list says`() {
        val server = f.request(smp)
        val pushed = objects.saveInParts(smp.id, WORLD, id = nextId())
        val background = objects.saveInParts(smp.id, WORLD + ("ops.json" to "[]"), background = true, id = nextId())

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

    // A pod that starts from the older one would lose what was played since.
    @Test
    fun `what another replica publishes meanwhile is not put back`() {
        val (older, newer) = List(2) { version(bedwars.id) }
        f.groupStore.promoteTemplate(bedwars.id, older.id)
        var promoted = false
        val slow =
            object : GroupStore by f.groupStore {
                override fun find(id: GroupId) =
                    f.groupStore.find(id).also {
                        if (!promoted) {
                            promoted = true
                            f.groupStore.promoteTemplate(id, newer.id)
                            versions.publishActive(id)
                        }
                    }
            }

        versionsWith(slow).publishActive(bedwars.id)

        ActiveTemplate.parseFrom(readModels.get(ReadModelKind.ACTIVE_TEMPLATE, "bedwars")).objectKey shouldBe
            newer.objectKey
    }

    @Test
    fun `a group without a template still has a read model, without an object key`() {
        versions.publishActive(bedwars.id)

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

    private fun versionsWith(
        groups: GroupStore,
        pods: PodGateway = f.pods,
    ) = TemplateVersions(
        f.servers,
        groups,
        store,
        readModels,
        f.unsaved,
        objects,
        pods,
        { UUID.randomUUID() },
        f.clock,
    )

    /** The pod of the group's server, whose container ended at [endedAt] and whose deletion was asked for at [deletedAt]. */
    private fun podOf(
        server: UUID,
        endedAt: Instant = f.clock.instant(),
        deletedAt: Instant = endedAt,
    ): Pod =
        PodBuilder()
            .withNewMetadata()
            .withLabels<String, String>(
                mapOf(PodLabels.SERVER_ID to server.toString(), PodLabels.GROUP to smp.id.value),
            ).withDeletionGracePeriodSeconds(GRACE_SECONDS)
            .withDeletionTimestamp(deletedAt.plusSeconds(GRACE_SECONDS).toString())
            .endMetadata()
            .withNewStatus()
            .addNewContainerStatus()
            .withName(PodLayout.SERVER_CONTAINER)
            .withNewState()
            .withNewTerminated()
            .withFinishedAt(endedAt.toString())
            .endTerminated()
            .endState()
            .endContainerStatus()
            .endStatus()
            .build()

    private fun version(groupId: GroupId): TemplateVersion {
        val id = nextId()
        val key = TemplateKeys.of(groupId, id)
        val by = Actor.system("a")
        return TemplateVersion(id, groupId, key, SHA, 1, TemplateSource.UPLOAD, by, f.clock.instant()).also(store::add)
    }

    /** Newer than any before. */
    private fun nextId(): UUID {
        f.clock.advance(Duration.ofSeconds(1))
        return ids.next()
    }

    private fun active() =
        f.groupStore
            .find(smp.id)
            ?.value
            ?.activeTemplateVersionId

    private fun uploaded(group: String) = key(group).also { objects.upload(it, ByteArray(SIZE.toInt()).inputStream()) }

    private fun key(group: String) = "templates/$group/${UUID.randomUUID()}.tar.gz"

    private companion object {
        val SHA = "a".repeat(64)
        const val SIZE = 16L
        const val GRACE_SECONDS = 600L
        val WORLD = mapOf("server.properties" to "motd=Hi", "world/level.dat" to "a level of some length")
        val WORLD_SIZE = WORLD.values.sumOf { it.length }.toLong()
    }
}
