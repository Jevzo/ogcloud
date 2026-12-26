package io.ogwars.cloud.controller.template

import io.ogwars.cloud.contracts.internal.v1.ActiveTemplate
import io.ogwars.cloud.controller.TestValkey
import io.ogwars.cloud.controller.config.BackupProperties
import io.ogwars.cloud.controller.config.BedrockProperties
import io.ogwars.cloud.controller.config.PodProperties
import io.ogwars.cloud.controller.kube.PodSpecBuilder
import io.ogwars.cloud.controller.lifecycle.LifecycleFixture
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.common.UuidV7Generator
import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.problem.PlatformProblem
import io.ogwars.cloud.domain.store.InMemoryObjectStore
import io.ogwars.cloud.domain.store.ReadModelKind
import io.ogwars.cloud.domain.store.TemplateVersionStore
import io.ogwars.cloud.domain.template.TemplateKeys
import io.ogwars.cloud.domain.template.TemplateSource
import io.ogwars.cloud.domain.template.TemplateVersion
import io.ogwars.cloud.livestate.ValkeyReadModelStore
import io.ogwars.cloud.storage.SavedInParts
import io.ogwars.cloud.storage.saveInParts
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.Random
import java.util.UUID

class RestoredTemplatesTest {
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
    private val ids = UuidV7Generator(f.clock, Random(1))
    private val restored = restoredWith(store)

    @Test
    fun `a group whose template no backup had goes back to its newest one that is there`() {
        val oldest = version(smp, stored = true)
        val kept = version(smp, stored = true)
        val lost = List(2) { version(smp, stored = false) }
        f.groupStore.promoteTemplate(smp.id, lost.last().id)
        mark()

        restored.runOnce()

        active(smp.id) shouldBe kept.id
        ActiveTemplate.parseFrom(readModels.get(ReadModelKind.ACTIVE_TEMPLATE, "smp")).objectKey shouldBe kept.objectKey
        store.findByGroup(smp.id).map { it.id } shouldContainExactlyInAnyOrder listOf(oldest.id, kept.id)
        val problem = f.problems.standing().single()
        problem.problem shouldBe PlatformProblem.TEMPLATES_LOST
        problem.detail shouldBe "smp"
        objects.objects.keys shouldBe
            setOf(oldest.objectKey, kept.objectKey, TemplateKeys.comparedMark(RESTORED_AS))
    }

    // Somebody emptied the bucket while the server was stopped; what its volume holds is newer than any copy.
    @Test
    fun `a world stays the template of its group while the volume that holds it is there`() {
        val older = version(smp, stored = true)
        volume(createdAt = f.clock.instant())
        val lost = List(2) { version(smp, stored = false) }
        f.groupStore.promoteTemplate(smp.id, lost.last().id)
        mark()

        restored.runOnce()

        active(smp.id) shouldBe lost.last().id
        store.findByGroup(smp.id).map { it.id } shouldContainExactlyInAnyOrder listOf(older.id, lost.last().id)
    }

    // The database went back to an earlier moment, while the volume and the bucket hold what was saved since.
    @Test
    fun `a world does not stay on a lost save while a newer one is stored`() {
        volume(createdAt = f.clock.instant())
        f.groupStore.promoteTemplate(smp.id, version(smp, stored = false).id)
        val newer = backgroundSave("newer")
        mark()

        restored.runOnce()

        val version = store.findByGroup(smp.id).single()
        version.objectKey shouldBe newer.objectKey
        active(smp.id) shouldBe version.id
        f.problems.standing().map { it.detail } shouldBe listOf("smp")
    }

    // Until then its row says that the group's template is lost, which keeps the cleanup away from the group.
    @Test
    fun `a lost save that a world stayed on is forgotten once the group has another template`() {
        volume(createdAt = f.clock.instant())
        val lost = version(smp, stored = false)
        f.groupStore.promoteTemplate(smp.id, lost.id)
        mark()
        repeat(2) { restored.runOnce() }
        store.findByGroup(smp.id).map { it.id } shouldBe listOf(lost.id)

        val next = version(smp, stored = true)
        f.groupStore.promoteTemplate(smp.id, next.id)
        restored.runOnce()

        store.findByGroup(smp.id).map { it.id } shouldBe listOf(next.id)
        objects.objects.keys shouldBe setOf(next.objectKey, TemplateKeys.comparedMark(RESTORED_AS))
    }

    @Test
    fun `a lost save that somebody brought back meanwhile is kept`() {
        volume(createdAt = f.clock.instant())
        val lost = version(smp, stored = false)
        f.groupStore.promoteTemplate(smp.id, lost.id)
        mark()
        restored.runOnce()
        objects.upload(lost.objectKey, byteArrayOf(1).inputStream())
        val next = version(smp, stored = true)
        f.groupStore.promoteTemplate(smp.id, next.id)

        restored.runOnce()

        store.findByGroup(smp.id).map { it.id } shouldContainExactlyInAnyOrder listOf(lost.id, next.id)
    }

    // On a new cluster the group may have asked for a server, and so for a volume, before its templates were back.
    @Test
    fun `a volume made after the save does not hold it`() {
        val older = version(smp, stored = true)
        f.groupStore.promoteTemplate(smp.id, version(smp, stored = false).id)
        volume(createdAt = f.clock.instant().plusSeconds(1))
        mark()

        restored.runOnce()

        active(smp.id) shouldBe older.id
    }

    @Test
    fun `the cleanup hears that the versions were compared, once they all were`() {
        val compared = TemplateKeys.comparedMark(RESTORED_AS)
        restored.runOnce()
        objects.head(compared) shouldBe null
        mark()

        restored.runOnce()

        objects.head(compared) shouldNotBe null
        objects.head(TemplateKeys.RESTORED_MARK) shouldBe null
    }

    @Test
    fun `a deleted group has its older template when somebody brings it back`() {
        val kept = version(smp, stored = true)
        val lost = version(smp, stored = false)
        f.groupStore.promoteTemplate(smp.id, lost.id)
        f.groupStore.softDelete(smp.id, f.clock.instant())
        mark()

        restored.runOnce()

        f.groupStore.restore(smp.id)
        active(smp.id) shouldBe kept.id
        store.findByGroup(smp.id).map { it.id } shouldBe listOf(kept.id)
    }

    @Test
    fun `a group that lost only an older version keeps its template`() {
        version(bedwars, stored = false)
        val active = version(bedwars, stored = true)
        f.groupStore.promoteTemplate(bedwars.id, active.id)
        mark()

        restored.runOnce()

        active(bedwars.id) shouldBe active.id
        store.findByGroup(bedwars.id).map { it.id } shouldBe listOf(active.id)
        f.problems.standing() shouldBe emptyList()
    }

    @Test
    fun `a world whose last save was not copied goes back to the background save that was, though it has no row`() {
        val stop = version(smp, stored = true)
        backgroundSave("older")
        val copied = backgroundSave("newer")
        f.groupStore.promoteTemplate(smp.id, version(smp, stored = false).id)
        mark()

        restored.runOnce()

        val version = store.findByGroup(smp.id).single { it.id != stop.id }
        active(smp.id) shouldBe version.id
        version.objectKey shouldBe copied.objectKey
        version.sha256 shouldBe copied.sha256
        version.sizeBytes shouldBe 5
        version.source shouldBe TemplateSource.BACKGROUND
        ActiveTemplate.parseFrom(readModels.get(ReadModelKind.ACTIVE_TEMPLATE, "smp")).sha256 shouldBe copied.sha256
    }

    @Test
    fun `a save newer than the restored database is there to choose, and an older one is not brought back`() {
        backgroundSave("older")
        val active = version(smp, stored = true)
        f.groupStore.promoteTemplate(smp.id, active.id)
        mark()
        restored.runOnce()
        store.findByGroup(smp.id).map { it.id } shouldBe listOf(active.id)

        val later = backgroundSave("later")
        mark()
        restored.runOnce()

        active(smp.id) shouldBe active.id
        store.findByGroup(smp.id).map { it.objectKey } shouldContainExactlyInAnyOrder
            listOf(active.objectKey, later.objectKey)
        f.problems.standing() shouldBe emptyList()
    }

    @Test
    fun `an unusable list is passed over`() {
        val stop = version(smp, stored = true)
        f.clock.advance(Duration.ofMinutes(1))
        objects.upload("templates/smp/${ids.next()}.parts", "not a list".byteInputStream())
        f.groupStore.promoteTemplate(smp.id, version(smp, stored = false).id)
        mark()

        restored.runOnce()

        active(smp.id) shouldBe stop.id
    }

    // The copy in the backup may have been cut short, or a part of it lost since.
    @Test
    fun `a save that lacks a part is as good as lost`() {
        val stop = version(smp, stored = true)
        val broken = backgroundSave("broken").also { objects.delete(it.parts.first()) }
        val active =
            TemplateVersion(
                ids.next(),
                smp.id,
                broken.objectKey,
                broken.sha256,
                1,
                TemplateSource.PUSH,
                Actor.system("test"),
                f.clock.instant(),
            ).also(store::add)
        f.groupStore.promoteTemplate(smp.id, active.id)
        backgroundSave("unnamed and broken too").also { objects.delete(it.parts.last()) }
        mark()

        restored.runOnce()

        active(smp.id) shouldBe stop.id
        store.findByGroup(smp.id).map { it.id } shouldBe listOf(stop.id)
        f.problems.standing().map { it.detail } shouldBe listOf("smp")
    }

    @Test
    fun `a group whose templates cannot be compared yet keeps nobody waiting and gets another try`() {
        val kept = listOf(smp, bedwars).associateWith { version(it, stored = true) }
        val lost = listOf(smp, bedwars).associateWith { version(it, stored = false) }
        lost.forEach { (group, version) -> f.groupStore.promoteTemplate(group.id, version.id) }
        mark()
        val failing =
            object : TemplateVersionStore by store {
                override fun delete(id: UUID) =
                    if (id == lost.getValue(smp).id) error("database unavailable") else store.delete(id)
            }

        restoredWith(failing).runOnce()

        active(bedwars.id) shouldBe kept.getValue(bedwars).id
        objects.head(TemplateKeys.RESTORED_MARK) shouldNotBe null

        restored.runOnce()

        store.findByGroup(smp.id).map { it.id } shouldBe listOf(kept.getValue(smp).id)
        objects.head(TemplateKeys.RESTORED_MARK) shouldBe null
        f.problems.standing().map { it.detail } shouldBe listOf("bedwars, smp")
    }

    @Test
    fun `a group without any archive keeps its versions and is named`() {
        val only = version(smp, stored = false)
        f.groupStore.promoteTemplate(smp.id, only.id)
        mark()

        restored.runOnce()

        active(smp.id) shouldBe only.id
        f.problems.standing().map { it.detail } shouldBe listOf("smp")
    }

    @Test
    fun `without a finished restore nothing changes, however much is missing`() {
        val missing = version(smp, stored = false)
        version(smp, stored = true)
        f.groupStore.promoteTemplate(smp.id, missing.id)

        restored.runOnce()

        active(smp.id) shouldBe missing.id
        store.findByGroup(smp.id).size shouldBe 2
    }

    private fun backgroundSave(content: String): SavedInParts {
        f.clock.advance(Duration.ofMinutes(1))
        return objects.saveInParts(smp.id, mapOf("world" to content), background = true, id = ids.next())
    }

    private fun restoredWith(templates: TemplateVersionStore) =
        RestoredTemplates(
            f.groupStore,
            templates,
            versions,
            objects,
            f.problems,
            f.pods,
            BackupProperties(restoredAs = RESTORED_AS),
            ids,
            f.clock,
        )

    private fun volume(createdAt: Instant) {
        val claim = PodSpecBuilder(PodProperties("registry", "2.0.0", "gateway:9443"), BedrockProperties())
        f.pods.ensureVolumeClaim(
            claim.staticVolumeClaim(smp).apply { metadata.creationTimestamp = createdAt.toString() },
        )
    }

    private fun mark() = objects.upload(TemplateKeys.RESTORED_MARK, byteArrayOf().inputStream())

    private fun active(id: GroupId) =
        f.groupStore
            .find(id)
            ?.value
            ?.activeTemplateVersionId

    private fun version(
        group: Group,
        stored: Boolean,
    ): TemplateVersion {
        f.clock.advance(Duration.ofMinutes(1))
        val id = UUID.randomUUID()
        val key = TemplateKeys.of(group.id, id)
        if (stored) objects.upload(key, byteArrayOf(1).inputStream())
        return TemplateVersion(
            id,
            group.id,
            key,
            "a".repeat(64),
            1,
            TemplateSource.PUSH,
            Actor.system("test"),
            f.clock.instant(),
        ).also(store::add)
    }

    private companion object {
        const val RESTORED_AS = "ogcloud-postgres-2"
    }
}
