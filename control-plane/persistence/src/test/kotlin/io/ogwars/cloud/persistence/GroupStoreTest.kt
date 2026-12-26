package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.ImageOverride
import io.ogwars.cloud.domain.group.ResourceSpec
import io.ogwars.cloud.domain.group.ScalingPolicy
import io.ogwars.cloud.domain.store.ConflictException
import io.ogwars.cloud.domain.store.DeletedGroup
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.Revisioned
import io.ogwars.cloud.domain.store.StaleUpdateException
import io.ogwars.cloud.domain.store.TemplateVersionStore
import io.ogwars.cloud.domain.template.TemplateSource
import io.ogwars.cloud.domain.template.TemplateVersion
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

@PersistenceTest
class GroupStoreTest(
    @Autowired private val groups: GroupStore,
    @Autowired private val templates: TemplateVersionStore,
) {
    // Not the seeded network default ("lobby"), which cannot be deleted.
    private val lobby =
        Group(
            id = GroupId("hub"),
            type = GroupType.DYNAMIC,
            profileId = "paper-26.3",
            scaling = ScalingPolicy(2, 10, 50, 0.8, 0.3, Duration.ofSeconds(60)),
            drainTimeout = Duration.ofSeconds(45),
            maintenance = false,
            resources = ResourceSpec("2Gi", "3Gi", "1", "2"),
            jvmFlags = "-XX:+UseG1GC",
            imageOverride = ImageOverride("ghcr.io/acme/lobby:1", "acme-pull"),
        )

    @Test
    fun `round-trips every field`() {
        groups.create(lobby)

        groups.find(GroupId("hub"))?.value shouldBe lobby
    }

    @Test
    fun `update replaces the version that was read`() {
        groups.create(lobby)
        val read = groups.find(lobby.id)?.revision ?: error("missing")
        val changed = lobby.copy(maintenance = true, scaling = lobby.scaling.copy(minOnline = 4))

        groups.update(read, changed)

        groups.find(lobby.id)?.value shouldBe changed
    }

    @Test
    fun `a concurrent change makes a stale update fail`() {
        groups.create(lobby)
        val read = groups.find(lobby.id)?.revision ?: error("missing")
        groups.update(read, lobby.copy(maintenance = true))

        shouldThrow<StaleUpdateException> { groups.update(read, lobby.copy(jvmFlags = "-Xmx2G")) }
    }

    @Test
    fun `soft-deleted groups disappear until restored`() {
        groups.create(lobby)

        groups.restore(lobby.id) shouldBe false
        val created = groups.find(lobby.id)?.revision ?: error("missing")
        groups.softDelete(lobby.id, NOW) shouldBe true
        groups.softDelete(lobby.id, NOW) shouldBe false
        groups.findAll().shouldBeEmpty()
        groups.deletedBefore(NOW.plusSeconds(1)) shouldContainExactly listOf(lobby.id)
        groups.findDeleted() shouldContainExactly listOf(DeletedGroup(Revisioned(lobby, created + 1), NOW))
        groups.allIds() shouldContainExactly setOf(lobby.id)

        groups.restore(lobby.id) shouldBe true
        groups.findAll().map { it.value } shouldContainExactly listOf(lobby)
    }

    @Test
    fun `a deleted group's id stays taken until its purge`() {
        groups.create(lobby)
        groups.softDelete(lobby.id, NOW)

        shouldThrow<ConflictException> { groups.create(lobby) }
    }

    @Test
    fun `purge removes the group with its template versions`() {
        groups.create(lobby)
        val version = template(1)
        templates.add(version)
        templates.find(version.id) shouldBe version
        groups.softDelete(lobby.id, NOW)

        groups.purge(lobby.id, deletedBefore = NOW.plusSeconds(1)) shouldBe true

        groups.deletedBefore(NOW.plusSeconds(1)).shouldBeEmpty()
        templates.findByGroup(lobby.id).shouldBeEmpty()
    }

    // A STATIC server saves every half an hour (D-0323), also while somebody has its group's page open.
    @Test
    fun `a promotion neither refuses an edit of the group nor is taken back by it`() {
        groups.create(lobby)
        val version = template(1).also(templates::add)
        val read = groups.find(lobby.id)?.revision ?: error("missing")

        groups.promoteTemplate(lobby.id, version.id)
        groups.update(read, lobby.copy(maintenance = true))

        groups.find(lobby.id)?.value shouldBe lobby.copy(maintenance = true, activeTemplateVersionId = version.id)
        shouldThrow<NoSuchElementException> { groups.promoteTemplate(GroupId("ghost"), version.id) }
    }

    @Test
    fun `what a deleted group's server saved as it stopped is there once the group is restored`() {
        groups.create(lobby)
        groups.softDelete(lobby.id, NOW)
        val last = template(1).also(templates::add)

        groups.promoteTemplate(lobby.id, last.id)
        groups.restore(lobby.id)

        groups.find(lobby.id)?.value?.activeTemplateVersionId shouldBe last.id
    }

    @Test
    fun `a template is replaced on a deleted group too, but only the one named`() {
        val (lost, kept) = List(2, ::template)
        groups.create(lobby)
        listOf(lost, kept).forEach(templates::add)
        groups.promoteTemplate(lobby.id, lost.id)
        groups.softDelete(lobby.id, NOW)

        groups.replaceTemplate(lobby.id, from = kept.id, to = lost.id) shouldBe false
        groups.replaceTemplate(lobby.id, from = lost.id, to = kept.id) shouldBe true

        groups.restore(lobby.id)
        groups.find(lobby.id)?.value?.activeTemplateVersionId shouldBe kept.id
    }

    @Test
    fun `the network's default group cannot be deleted`() {
        groups.create(lobby.copy(id = GroupId("lobby")))

        shouldThrow<ConflictException> { groups.softDelete(GroupId("lobby"), NOW) }
    }

    @Test
    fun `the active template version cannot be deleted`() {
        groups.create(lobby)
        val versions = List(2, ::template)
        versions.forEach(templates::add)
        groups.promoteTemplate(lobby.id, versions[0].id)

        shouldThrow<ConflictException> { templates.delete(versions[0].id) }
        templates.delete(versions[1].id)
        templates.findByGroup(lobby.id).map { it.id } shouldBe listOf(versions[0].id)
    }

    // The lock ends with the transaction, so the test must not have one of its own around it.
    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun `whoever is alone with a group's templates keeps others out of that group only`() {
        val order = ConcurrentLinkedQueue<String>()
        val inside = CountDownLatch(1)
        val others = Executors.newVirtualThreadPerTaskExecutor()
        others.use {
            templates.exclusively(lobby.id) {
                val same =
                    others.submit {
                        inside.countDown()
                        templates.exclusively(lobby.id) { order += "the same group" }
                    }
                inside.await()
                others.submit { templates.exclusively(GroupId("smp")) { order += "another group" } }.get()
                shouldThrow<TimeoutException> { same.get(300, TimeUnit.MILLISECONDS) }
                order += "done"
            }
        }

        order.toList() shouldBe listOf("another group", "done", "the same group")
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun `a version whose promotion fails is not there either`() {
        val group = lobby.copy(id = GroupId("not-both"))
        groups.create(group)
        val version = template(1).copy(groupId = group.id)

        shouldThrow<NoSuchElementException> {
            templates.exclusively(group.id) {
                templates.add(version)
                groups.promoteTemplate(GroupId("ghost"), version.id)
            }
        }

        templates.find(version.id) shouldBe null
        groups.softDelete(group.id, NOW)
        groups.purge(group.id, deletedBefore = NOW.plusSeconds(1))
    }

    @Test
    fun `a background save is a source of its own`() {
        groups.create(lobby)
        val saved = template(1).copy(source = TemplateSource.BACKGROUND)

        templates.add(saved)

        templates.find(saved.id) shouldBe saved
    }

    @Test
    fun `a group restored before the purge survives it`() {
        groups.create(lobby)
        groups.softDelete(lobby.id, NOW)
        groups.restore(lobby.id)

        groups.purge(lobby.id, deletedBefore = NOW.plusSeconds(1)) shouldBe false
        groups.find(lobby.id)?.value shouldBe lobby
    }

    private fun template(number: Int) =
        TemplateVersion(
            UUID.randomUUID(),
            lobby.id,
            "templates/hub/$number.tar.gz",
            "a".repeat(64),
            10,
            TemplateSource.UPLOAD,
            Actor.system("test"),
            NOW,
        )
}
