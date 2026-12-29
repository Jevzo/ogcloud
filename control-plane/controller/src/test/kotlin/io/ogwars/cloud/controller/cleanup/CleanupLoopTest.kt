package io.ogwars.cloud.controller.cleanup

import io.ogwars.cloud.contracts.internal.v1.RuntimeBundle
import io.ogwars.cloud.contracts.internal.v1.RuntimeBundleArtifact
import io.ogwars.cloud.controller.TestValkey
import io.ogwars.cloud.controller.config.BackupProperties
import io.ogwars.cloud.controller.config.BedrockProperties
import io.ogwars.cloud.controller.config.CleanupProperties
import io.ogwars.cloud.controller.config.PodProperties
import io.ogwars.cloud.controller.kube.PodSpecBuilder
import io.ogwars.cloud.controller.lifecycle.LifecycleFixture
import io.ogwars.cloud.controller.runtime.InMemoryRuntimeArtifactStore
import io.ogwars.cloud.controller.template.InMemoryTemplateVersionStore
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.job.Job
import io.ogwars.cloud.domain.job.JobKinds
import io.ogwars.cloud.domain.job.JobState
import io.ogwars.cloud.domain.moderation.CaseFile
import io.ogwars.cloud.domain.retention.RetentionKind
import io.ogwars.cloud.domain.runtime.RuntimeArtifact
import io.ogwars.cloud.domain.store.CaseFileStore
import io.ogwars.cloud.domain.store.ConflictException
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.InMemoryObjectStore
import io.ogwars.cloud.domain.store.ReadModelKind
import io.ogwars.cloud.domain.store.RetentionStore
import io.ogwars.cloud.domain.store.TemplateVersionStore
import io.ogwars.cloud.domain.template.PackKeys
import io.ogwars.cloud.domain.template.TemplateKeys
import io.ogwars.cloud.domain.template.TemplateSource
import io.ogwars.cloud.domain.template.TemplateVersion
import io.ogwars.cloud.livestate.ValkeyReadModelStore
import io.ogwars.cloud.persistence.JdbcJobStore
import io.ogwars.cloud.persistence.JsonCodec
import io.ogwars.cloud.persistence.TestDatabase
import io.ogwars.cloud.storage.SavedInParts
import io.ogwars.cloud.storage.saveInParts
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID

class CleanupLoopTest {
    private val bedwars = group(id = "bedwars")
    private val smp = group(GroupType.STATIC, id = "smp")
    private val f = LifecycleFixture(listOf(group(id = "lobby"), bedwars, smp))
    private val objects = InMemoryObjectStore()
    private val templates = InMemoryTemplateVersionStore()
    private val artifacts = InMemoryRuntimeArtifactStore()
    private val files = mockk<CaseFileStore> { every { known(any()) } returns emptySet() }
    private val readModels = ValkeyReadModelStore(TestValkey.connection)
    private val jobs = JdbcJobStore(TestDatabase.jdbc, JsonCodec())
    private val records =
        FakeRetentionStore(
            RetentionKind.entries.associateWith {
                if (it ==
                    RetentionKind.AUDIT_LOG
                ) {
                    2500
                } else {
                    1
                }
            },
        )
    private val claims =
        PodSpecBuilder(PodProperties("ghcr.io/jevzo/ogcloud", "2.0.0", "gateway:9443"), BedrockProperties())

    init {
        TestDatabase.jdbc.sql("delete from jobs").update()
    }

    @Test
    fun `old records go in bounded batches, each kind after its own time`() {
        loop().runOnce()

        records.deletes shouldContainExactly
            listOf(RetentionKind.AUDIT_LOG to 1000, RetentionKind.AUDIT_LOG to 1000, RetentionKind.AUDIT_LOG to 500) +
            listOf(
                RetentionKind.SCALING_LOG,
                RetentionKind.FINISHED_JOB,
                RetentionKind.ERASED_PUNISHMENT,
                RetentionKind.ADDRESS,
            ).map { it to 1 }
        records.cutoffs.mapValues { Duration.between(it.value, f.clock.instant()).toDays() } shouldBe
            mapOf(
                RetentionKind.AUDIT_LOG to 90L,
                RetentionKind.SCALING_LOG to 30L,
                RetentionKind.FINISHED_JOB to 30L,
                RetentionKind.ERASED_PUNISHMENT to 0L,
                RetentionKind.ADDRESS to 30L,
            )
    }

    @Test
    fun `a group keeps its active template plus the three newest others`() {
        val versions = (0L..5L).map { template(bedwars.id, age = Duration.ofDays(10 - it)) }
        f.groupStore.promoteTemplate(bedwars.id, versions.first().id)

        loop().runOnce()

        templates.findByGroup(bedwars.id).map { it.id } shouldContainExactlyInAnyOrder
            listOf(versions[0], versions[3], versions[4], versions[5]).map { it.id }
        objects.objects.keys shouldBe templates.findByGroup(bedwars.id).map { it.objectKey }.toSet()
    }

    @Test
    fun `a deleted group is purged after its grace period with its volume and archives`() {
        template(smp.id, age = Duration.ofDays(1))
        f.pods.ensureVolumeClaim(claims.staticVolumeClaim(smp))
        readModels.put(ReadModelKind.GROUP, "smp", byteArrayOf(1))
        f.unsaved.mark(smp.id, UUID.randomUUID())
        f.failures.pause(smp.id)
        f.groupStore.softDelete(smp.id, f.clock.instant())
        f.clock.advance(Duration.ofDays(8))

        loop().runOnce()

        f.groupStore.findDeleted() shouldBe emptyList()
        objects.objects shouldBe emptyMap()
        f.pods.claims shouldBe emptyList()
        readModels.get(ReadModelKind.GROUP, "smp") shouldBe null
        f.unsaved.isMarked(smp.id) shouldBe false
        f.failures.isPaused(smp.id) shouldBe false
    }

    // Between a query for the live groups and one for the deleted ones, a restore hides a group from both.
    @Test
    fun `a group restored or created while the cleanup looks keeps its volume and archives`() {
        template(smp.id, age = Duration.ofDays(2))
        f.pods.ensureVolumeClaim(claims.staticVolumeClaim(smp))
        f.groupStore.softDelete(smp.id, f.clock.instant())
        val restoring =
            object : GroupStore by f.groupStore {
                override fun findAll() = f.groupStore.findAll().also { f.groupStore.restore(smp.id) }
            }

        loop(groups = restoring).runOnce()

        objects.objects.size shouldBe 1
        f.pods.claims.map { it.metadata.name } shouldContainExactly listOf("static-smp")
    }

    @Test
    fun `a deleted group within its grace period, or with servers left, stays`() {
        f.request(bedwars)
        f.groupStore.softDelete(bedwars.id, f.clock.instant())
        f.groupStore.softDelete(smp.id, f.clock.instant())
        f.clock.advance(Duration.ofDays(8))
        f.groupStore.restore(smp.id)
        f.groupStore.softDelete(smp.id, f.clock.instant())

        loop().runOnce()

        f.groupStore.findDeleted().map { it.group.value.id } shouldContainExactlyInAnyOrder listOf(bedwars.id, smp.id)
    }

    @Test
    fun `replaced runtime files go once they are old and no rollout uses them`() {
        objects.upload("runtime/paper-26.3/aaa/ogcloud-paper.jar", "old".byteInputStream())
        objects.upload("runtime/paper-26.3/bbb/ogcloud-paper.jar", "current".byteInputStream())
        objects.upload("runtime/velocity/ccc/ViaVersion.jar", "rolling out".byteInputStream())
        artifacts.save(
            RuntimeArtifact(
                "paper-26.3",
                "plugins/ogcloud-paper.jar",
                "runtime/paper-26.3/bbb/ogcloud-paper.jar",
                "image",
                "b".repeat(64),
                7,
                Instant.EPOCH,
            ),
        )
        jobs.create(
            Job(
                UUID.randomUUID(),
                JobKinds.BUNDLE_ROLLOUT,
                JobState.RUNNING,
                mapOf(JobKinds.PROFILE_ID to "velocity"),
                emptyMap(),
                0,
                1,
                "",
                ADMIN,
                Instant.EPOCH,
            ),
        )
        objects.now = f.clock.instant()
        objects.upload("runtime/paper-26.3/ddd/ogcloud-paper.jar", "uploading".byteInputStream())

        loop().runOnce()

        objects.objects.keys shouldContainExactlyInAnyOrder
            listOf(
                "runtime/paper-26.3/bbb/ogcloud-paper.jar",
                "runtime/velocity/ccc/ViaVersion.jar",
                "runtime/paper-26.3/ddd/ogcloud-paper.jar",
            )
    }

    @Test
    fun `a group deleted by an API whose clock runs ahead keeps its volume`() {
        f.pods.ensureVolumeClaim(claims.staticVolumeClaim(smp))
        f.groupStore.softDelete(smp.id, f.clock.instant().plus(Duration.ofMinutes(5)))

        loop().runOnce()

        f.pods.claims.map { it.metadata.name } shouldContainExactly listOf("static-smp")
    }

    @Test
    fun `unregistered template uploads and claims of unknown groups go`() {
        objects.upload("templates/bedwars/abandoned.tar.gz", "x".byteInputStream())
        f.pods.ensureVolumeClaim(claims.staticVolumeClaim(group(GroupType.STATIC, id = "ghost")))
        f.pods.ensureVolumeClaim(claims.staticVolumeClaim(smp))

        loop().runOnce()

        objects.objects shouldBe emptyMap()
        f.pods.claims.map { it.metadata.name } shouldContainExactly listOf("static-smp")
    }

    @Test
    fun `a part goes once no stored list names it, whether its version has a record yet or not`() {
        val kept = saved(smp.id, mapOf("world" to "the same start, then this"))
        val gone = saved(smp.id, mapOf("world" to "the same start, then something else"))
        val ofNobody = saved(GroupId("ghost"), mapOf("world" to "left behind"))
        listOf(gone, ofNobody).forEach(::forget)
        objects.now = f.clock.instant()
        val fresh = saved(smp.id, mapOf("world" to "sent a moment ago")).also(::forget)
        // Its list is stored, the controller has not heard of it: a day later it goes, and its parts the next time.
        val unregistered = saved(bedwars.id, mapOf("world" to "about to be registered"))

        loop().runOnce()

        objects.objects.keys shouldContainExactlyInAnyOrder
            (kept.parts + fresh.parts + unregistered.parts).toSet() + kept.objectKey + unregistered.objectKey
    }

    @Test
    fun `a part stays when a save that may name it came in just before it went`() {
        val old = saved(smp.id, mapOf("world" to "left by an older save")).also(::forget)
        lateinit var newer: SavedInParts
        templates.beforeExclusively = { newer = objects.saveInParts(smp.id, mapOf("world" to "left by an older save")) }
        objects.now = f.clock.instant()

        loop().runOnce()

        newer.parts.shouldContainAll(old.parts)
        objects.objects.keys shouldContainAll old.parts
    }

    @Test
    fun `parts stay while one of their group's lists cannot be read, and the others' go`() {
        val unreadable = saved(smp.id, mapOf("world" to "nobody knows"))
        objects.upload(unreadable.objectKey, "not a list".byteInputStream())
        saved(GroupId("ghost"), mapOf("world" to "left behind")).also(::forget)

        loop().runOnce()

        objects.objects.keys shouldBe unreadable.parts.toSet() + unreadable.objectKey
    }

    // As after a restore, or for somebody who emptied the bucket: the list may still come back from a backup.
    @Test
    fun `nothing of a group goes while one of its versions is not stored, and the others' does`() {
        val lost = saved(smp.id, mapOf("world" to "its list is gone"))
        objects.delete(lost.objectKey)
        val unregistered = "templates/smp/${UUID.randomUUID()}.parts"
        objects.upload(unregistered, "a list nobody named yet".byteInputStream())
        objects.upload("templates/bedwars/abandoned.tar.gz", "x".byteInputStream())
        saved(bedwars.id, mapOf("world" to "left behind")).also(::forget)

        loop().runOnce()

        objects.objects.keys shouldBe lost.parts.toSet() + unregistered
    }

    // The database may be older than the bucket, and its newest saves are what somebody restored it for.
    @Test
    fun `a restored cluster keeps templates nobody names until they were compared with the database`() {
        saved(smp.id, mapOf("world" to "made after the restored moment")).also { templates.delete(rowOf(it).id) }
        val before = objects.objects.keys.toSet()

        loop(restoredAs = "ogcloud-postgres-2").runOnce()
        objects.objects.keys shouldBe before

        val mark = TemplateKeys.comparedMark("ogcloud-postgres-2")
        objects.upload(mark, "".byteInputStream())
        repeat(2) { loop(restoredAs = "ogcloud-postgres-2").runOnce() }
        objects.objects.keys shouldBe setOf(mark)
    }

    @Test
    fun `staged modpacks go once no import waits for them`() {
        val importing = UUID.randomUUID()
        val refused = UUID.randomUUID()
        val group = mapOf(JobKinds.GROUP_ID to "bedwars")
        mapOf(importing to JobState.RUNNING, refused to JobState.FAILED).forEach { (id, state) ->
            jobs.create(
                Job(id, JobKinds.TEMPLATE_IMPORT, state, group, emptyMap(), 0, 1, "", ADMIN, Instant.EPOCH),
            )
            objects.upload(PackKeys.of(id), "pack".byteInputStream())
        }
        objects.now = f.clock.instant()
        val uploading = UUID.randomUUID()
        objects.upload(PackKeys.of(uploading), "pack".byteInputStream())

        loop().runOnce()

        objects.objects.keys shouldContainExactlyInAnyOrder listOf(PackKeys.of(importing), PackKeys.of(uploading))
    }

    @Test
    fun `files go once no case knows them`() {
        val case = UUID.randomUUID()
        val (known, forgotten, uploading) = List(3) { CaseFile.keyOf(case, UUID.randomUUID()) }
        // As some S3 tools leave behind.
        val folder = "case-files/$case/"
        every { files.known(any()) } returns setOf(UUID.fromString(known.substringAfterLast('/')))
        listOf(folder, known, forgotten).forEach { objects.upload(it, "picture".byteInputStream()) }
        objects.now = f.clock.instant()
        objects.upload(uploading, "picture".byteInputStream())

        loop().runOnce()

        objects.objects.keys shouldContainExactlyInAnyOrder listOf(folder, known, uploading)
    }

    @Test
    fun `an upload gets a day before it counts as abandoned`() {
        val grace = Duration.ofDays(1)
        objects.now = f.clock.instant().minus(grace)
        objects.upload("templates/bedwars/registering.tar.gz", "x".byteInputStream())
        objects.now = objects.now.minusSeconds(1)
        objects.upload("templates/bedwars/abandoned.tar.gz", "x".byteInputStream())

        loop().runOnce()

        objects.objects.keys shouldContainExactly setOf("templates/bedwars/registering.tar.gz")
        objects.abortedBefore shouldBe f.clock.instant().minus(grace)
    }

    @Test
    fun `a template version that is promoted while the cleanup runs keeps its archive`() {
        val versions = (0L..4L).map { template(bedwars.id, age = Duration.ofDays(10 - it)) }
        val promoted = versions.first()
        val promoting =
            object : TemplateVersionStore by templates {
                override fun delete(id: UUID) =
                    if (id == promoted.id) throw ConflictException("version $id is active") else templates.delete(id)
            }

        loop(templates = promoting).runOnce()

        objects.objects.keys shouldContainExactlyInAnyOrder
            listOf(0, 2, 3, 4).map { versions[it].objectKey }
    }

    @Test
    fun `a category that fails leaves the others their turn`() {
        objects.upload("templates/bedwars/abandoned.tar.gz", "x".byteInputStream())
        val failing =
            object : RetentionStore by records {
                override fun deleteOlderThan(
                    kind: RetentionKind,
                    cutoff: Instant,
                    limit: Int,
                ): Int = throw IllegalStateException("database unavailable")
            }

        loop(records = failing).runOnce()

        objects.objects shouldBe emptyMap()
    }

    // A sync that could not download one file has replaced the others' rows, but not what pods are given.
    @Test
    fun `files the published bundle names stay, whatever the records say`() {
        val published = "runtime/paper-26.3/aaa/ogcloud-paper.jar"
        objects.upload(published, "old".byteInputStream())
        readModels.put(
            ReadModelKind.RUNTIME_BUNDLE,
            "paper-26.3",
            RuntimeBundle
                .newBuilder()
                .addArtifacts(RuntimeBundleArtifact.newBuilder().setObjectKey(published))
                .build()
                .toByteArray(),
        )

        loop().runOnce()

        objects.objects.keys shouldContainExactly setOf(published)
    }

    @Test
    fun `a dry run deletes nothing`() {
        objects.upload("templates/bedwars/abandoned.tar.gz", "x".byteInputStream())
        f.pods.ensureVolumeClaim(claims.staticVolumeClaim(group(GroupType.STATIC, id = "ghost")))

        loop(dryRun = true).runOnce()

        objects.objects.size shouldBe 1
        f.pods.claims.size shouldBe 1
        records.deletes shouldBe emptyList()
    }

    private fun loop(
        dryRun: Boolean = false,
        records: RetentionStore = this.records,
        templates: TemplateVersionStore = this.templates,
        groups: GroupStore = f.groupStore,
        restoredAs: String = "",
    ) = CleanupLoop(
        records,
        groups,
        templates,
        artifacts,
        objects,
        f.servers,
        jobs,
        readModels,
        f.unsaved,
        f.failures,
        files,
        f.pods,
        CleanupProperties(dryRun = dryRun),
        BackupProperties(restoredAs = restoredAs),
        f.clock,
        SimpleMeterRegistry(),
    )

    private fun template(
        groupId: GroupId,
        age: Duration,
    ): TemplateVersion {
        val key = "templates/$groupId/${UUID.randomUUID()}.tar.gz"
        objects.upload(key, "archive".byteInputStream())
        return version(groupId, key, age).also(templates::add)
    }

    private fun saved(
        groupId: GroupId,
        files: Map<String, String>,
    ): SavedInParts =
        objects.saveInParts(groupId, files).also {
            if (objects.now < f.clock.instant()) templates.add(version(groupId, it.objectKey, Duration.ofDays(1)))
        }

    private fun forget(save: SavedInParts) {
        objects.delete(save.objectKey)
        listOf(smp.id, bedwars.id, GroupId("ghost"))
            .flatMap(templates::findByGroup)
            .filter { it.objectKey == save.objectKey }
            .forEach { templates.delete(it.id) }
    }

    private fun rowOf(save: SavedInParts) = templates.findByGroup(smp.id).single { it.objectKey == save.objectKey }

    private fun version(
        groupId: GroupId,
        objectKey: String,
        age: Duration,
    ) = TemplateVersion(
        UUID.randomUUID(),
        groupId,
        objectKey,
        "a".repeat(64),
        1,
        TemplateSource.UPLOAD,
        ADMIN,
        f.clock.instant().minus(age),
    )

    /** Pretends [pending] old records per kind exist and records each batch it deletes. */
    private class FakeRetentionStore(
        pending: Map<RetentionKind, Int>,
    ) : RetentionStore {
        private val remaining = pending.toMutableMap()
        val deletes = mutableListOf<Pair<RetentionKind, Int>>()
        val cutoffs = mutableMapOf<RetentionKind, Instant>()

        override fun countOlderThan(
            kind: RetentionKind,
            cutoff: Instant,
        ) = remaining.getValue(kind).toLong()

        override fun deleteOlderThan(
            kind: RetentionKind,
            cutoff: Instant,
            limit: Int,
        ): Int {
            val batch = minOf(limit, remaining.getValue(kind))
            remaining[kind] = remaining.getValue(kind) - batch
            deletes += kind to batch
            cutoffs[kind] = cutoff
            return batch
        }
    }

    private companion object {
        val ADMIN = Actor.system("test")
    }
}
