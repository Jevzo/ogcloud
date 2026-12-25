package io.ogwars.cloud.controller.template

import io.ogwars.cloud.contracts.internal.v1.ActiveTemplate
import io.ogwars.cloud.controller.TestValkey
import io.ogwars.cloud.controller.lifecycle.LifecycleFixture
import io.ogwars.cloud.controller.runtime.InMemoryObjectStore
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.problem.PlatformProblem
import io.ogwars.cloud.domain.store.ReadModelKind
import io.ogwars.cloud.domain.template.TemplateKeys
import io.ogwars.cloud.domain.template.TemplateSource
import io.ogwars.cloud.domain.template.TemplateVersion
import io.ogwars.cloud.livestate.ValkeyReadModelStore
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Duration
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
    private val restored = RestoredTemplates(f.groupStore, store, versions, objects, f.problems, f.clock)

    @Test
    fun `a group whose template no backup had goes back to its newest one that is there`() {
        val oldest = version(smp, stored = true)
        val kept = version(smp, stored = true)
        val lost = List(2) { version(smp, stored = false) }
        versions.promote(smp.id, lost.last().id)
        mark()

        restored.runOnce()

        active(smp.id) shouldBe kept.id
        ActiveTemplate.parseFrom(readModels.get(ReadModelKind.ACTIVE_TEMPLATE, "smp")).objectKey shouldBe kept.objectKey
        store.findByGroup(smp.id).map { it.id } shouldContainExactlyInAnyOrder listOf(oldest.id, kept.id)
        val problem = f.problems.standing().single()
        problem.problem shouldBe PlatformProblem.TEMPLATES_LOST
        problem.detail shouldBe "smp"
        objects.objects.keys shouldBe setOf(oldest.objectKey, kept.objectKey)
    }

    @Test
    fun `a deleted group has its older template when somebody brings it back`() {
        val kept = version(smp, stored = true)
        val lost = version(smp, stored = false)
        versions.promote(smp.id, lost.id)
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
        versions.promote(bedwars.id, active.id)
        mark()

        restored.runOnce()

        active(bedwars.id) shouldBe active.id
        store.findByGroup(bedwars.id).map { it.id } shouldBe listOf(active.id)
        f.problems.standing() shouldBe emptyList()
    }

    @Test
    fun `a group without any archive keeps its versions and is named`() {
        val only = version(smp, stored = false)
        versions.promote(smp.id, only.id)
        mark()

        restored.runOnce()

        active(smp.id) shouldBe only.id
        f.problems.standing().map { it.detail } shouldBe listOf("smp")
    }

    @Test
    fun `without a finished restore nothing changes, however much is missing`() {
        val missing = version(smp, stored = false)
        version(smp, stored = true)
        versions.promote(smp.id, missing.id)

        restored.runOnce()

        active(smp.id) shouldBe missing.id
        store.findByGroup(smp.id).size shouldBe 2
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
}
