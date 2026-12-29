package io.ogwars.cloud.controller.cleanup

import io.ogwars.cloud.contracts.internal.v1.RuntimeBundle
import io.ogwars.cloud.controller.config.BackupProperties
import io.ogwars.cloud.controller.config.CleanupProperties
import io.ogwars.cloud.controller.kube.PodGateway
import io.ogwars.cloud.controller.kube.PodLabels
import io.ogwars.cloud.controller.kube.PodSpecBuilder
import io.ogwars.cloud.controller.leader.LeaderLoop
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.job.JobKinds
import io.ogwars.cloud.domain.moderation.CaseFile
import io.ogwars.cloud.domain.moderation.CaseFileObjects
import io.ogwars.cloud.domain.retention.RetentionKind
import io.ogwars.cloud.domain.retention.RetentionPolicy
import io.ogwars.cloud.domain.runtime.RuntimeProfile
import io.ogwars.cloud.domain.runtime.RuntimeProfiles
import io.ogwars.cloud.domain.store.CaseFileStore
import io.ogwars.cloud.domain.store.ConflictException
import io.ogwars.cloud.domain.store.CrashFailureStore
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.JobStore
import io.ogwars.cloud.domain.store.ObjectStore
import io.ogwars.cloud.domain.store.ReadModelKind
import io.ogwars.cloud.domain.store.ReadModelStore
import io.ogwars.cloud.domain.store.RetentionStore
import io.ogwars.cloud.domain.store.RuntimeArtifactStore
import io.ogwars.cloud.domain.store.ServerStateStore
import io.ogwars.cloud.domain.store.TemplateVersionStore
import io.ogwars.cloud.domain.store.UnsavedWorldStore
import io.ogwars.cloud.domain.template.PackKeys
import io.ogwars.cloud.domain.template.TemplateKeys
import io.ogwars.cloud.domain.template.TemplateObjects
import io.ogwars.cloud.storage.PartSum
import io.ogwars.cloud.storage.SavedPart
import io.ogwars.cloud.storage.SavedTemplates
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Nothing piles up (D-0043): old logs and jobs, surplus template versions, purged groups, replaced runtime files,
 * orphan objects and volume claims, and abandoned uploads are deleted on the leader. Anything still referenced stays;
 * a dry run only counts.
 */
@Component
class CleanupLoop(
    private val retention: RetentionStore,
    private val groups: GroupStore,
    private val templates: TemplateVersionStore,
    private val artifacts: RuntimeArtifactStore,
    private val objects: ObjectStore,
    private val servers: ServerStateStore,
    private val jobs: JobStore,
    private val readModels: ReadModelStore,
    private val unsaved: UnsavedWorldStore,
    private val failures: CrashFailureStore,
    private val caseFiles: CaseFileStore,
    private val pods: PodGateway,
    private val properties: CleanupProperties,
    private val backups: BackupProperties,
    private val clock: Clock,
    private val meters: MeterRegistry,
) : LeaderLoop {
    private val log = LoggerFactory.getLogger(javaClass)
    private val policy = RetentionPolicy(properties.retention)
    private val saved = SavedTemplates(objects)

    override val name = "cleanup"
    override val interval: Duration get() = properties.interval

    override fun runOnce() {
        val now = clock.instant()
        category("records") { records(now) }
        category("template-versions") { templateVersions() }
        category("deleted-groups") { deletedGroups(now) }
        category("runtime-objects") { runtimeObjects(now) }
        if (isCompared()) {
            category("template-objects") { templateObjects(now) }
            category("template-parts") { templateParts(now) }
        }
        category("staged-packs") { stagedPacks(now) }
        category("case-files") { caseFiles(now) }
        category("volume-claims") { orphanVolumeClaims() }
        category("multipart-uploads") {
            if (properties.dryRun) 0 else objects.abortStaleUploads(now.minus(properties.orphanGrace))
        }
    }

    /** A restored database does not know the newest saves, so nothing counts as nobody's before they were looked for. */
    private fun isCompared(): Boolean =
        backups.restoredAs.isEmpty() || objects.head(TemplateKeys.comparedMark(backups.restoredAs)) != null

    private fun records(now: Instant): Int =
        RetentionKind.entries.sumOf { kind ->
            val cutoff = policy.cutoff(kind, now)
            if (properties.dryRun) return@sumOf retention.countOlderThan(kind, cutoff).toInt()
            var deleted = 0
            repeat(properties.maxBatches) {
                val batch = retention.deleteOlderThan(kind, cutoff, properties.batchSize)
                deleted += batch
                if (batch < properties.batchSize) return@sumOf deleted
            }
            deleted
        }

    private fun templateVersions(): Int =
        groups.findAll().map { it.value }.sumOf { group ->
            val surplus =
                policy.templateVersionsToDelete(
                    templates.findByGroup(group.id),
                    group.activeTemplateVersionId,
                )
            if (!properties.dryRun) {
                surplus.forEach { version ->
                    // The row goes first: the store refuses a version promoted meanwhile, which keeps its object.
                    try {
                        templates.delete(version.id)
                        objects.delete(version.objectKey)
                    } catch (e: ConflictException) {
                        log.info("Keeping template version {}: {}", version.id, e.message)
                    }
                }
            }
            surplus.size
        }

    /** Soft-deleted groups past their grace period, once none of their servers is left. */
    private fun deletedGroups(now: Instant): Int {
        val cutoff = now.minus(properties.retention.deletedGroupGrace)
        val due = groups.deletedBefore(cutoff).filter { servers.listByGroup(it).isEmpty() }
        if (properties.dryRun) return due.size
        return due.count { id -> purge(id, cutoff) }
    }

    private fun purge(
        id: GroupId,
        cutoff: Instant,
    ): Boolean {
        val objectKeys = templates.findByGroup(id).map { it.objectKey }
        if (!groups.purge(id, cutoff)) return false
        objectKeys.forEach(objects::delete)
        pods.deleteVolumeClaim(PodSpecBuilder.staticClaimName(id))
        unsaved.clear(id)
        failures.clear(id)
        listOf(
            ReadModelKind.GROUP,
            ReadModelKind.ACTIVE_TEMPLATE,
            ReadModelKind.NPCS_BY_GROUP,
            ReadModelKind.PORTALS_BY_GROUP,
        ).forEach { readModels.delete(it, id.value) }
        log.info("Purged group {} and {} template versions", id, objectKeys.size)
        return true
    }

    /**
     * Files a bundle no longer references, once no rollout of that profile still runs (D-0079). What pods are given
     * counts next to the records: a sync that cannot get one file replaces the others' records, not the manifest.
     */
    private fun runtimeObjects(now: Instant): Int {
        val rollingOut =
            jobs
                .findActive()
                .filter {
                    it.kind == JobKinds.BUNDLE_ROLLOUT
                }.mapNotNull { it.payload[JobKinds.PROFILE_ID] }
                .toSet()
        val referenced = RuntimeProfiles.ALL.flatMapTo(HashSet()) { recorded(it) + published(it) }
        val orphans =
            objects
                .list(RUNTIME_PREFIX)
                .filter { it.key !in referenced && it.lastModified.isBefore(now.minus(properties.orphanGrace)) }
                .filter { it.key.removePrefix(RUNTIME_PREFIX).substringBefore('/') !in rollingOut }
        return deleteObjects(orphans.map { it.key })
    }

    private fun recorded(profile: RuntimeProfile) = artifacts.findByProfile(profile.id).map { it.objectKey }

    private fun published(profile: RuntimeProfile) =
        readModels
            .get(ReadModelKind.RUNTIME_BUNDLE, profile.id)
            ?.let(RuntimeBundle::parseFrom)
            ?.artifactsList
            .orEmpty()
            .map { it.objectKey }

    /** Archives and lists no template version points at, e.g. uploads that were never registered. */
    private fun templateObjects(now: Instant): Int =
        eachGroupIn(TemplateKeys.PREFIX) { groupId ->
            // Listed first, so that whatever is registered meanwhile has its row by the time it is looked for.
            val stored = objects.list(TemplateKeys.versionsOf(groupId))
            val named = storedVersions(groupId)
            val orphans =
                stored.filter { it.key !in named && it.lastModified.isBefore(now.minus(properties.orphanGrace)) }
            deleteObjects(orphans.map { it.key })
        }

    /** Parts that no stored list names (D-0323), also those of groups that no longer exist. */
    private fun templateParts(now: Instant): Int =
        eachGroupIn(TemplateObjects.PARTS_PREFIX) { groupId ->
            storedVersions(groupId)
            unnamedParts(groupId, now)
        }

    /**
     * The objects of the group's versions. While one is not stored, nobody knows what the group still needs: its list may
     * come back from a backup, but the parts that one names would not.
     */
    private fun storedVersions(groupId: GroupId): Set<String> {
        val versions = templates.findByGroup(groupId)
        versions
            .filter { objects.head(it.objectKey) == null }
            // Somebody may have deleted it just now.
            .find { templates.find(it.id) != null }
            ?.let { throw IllegalStateException("${it.objectKey} is not stored") }
        return versions.mapTo(HashSet()) { it.objectKey }
    }

    /** Runs [clean] for each group with something below [prefix], so that one's trouble does not take the others' turn. */
    private fun eachGroupIn(
        prefix: String,
        clean: (GroupId) -> Int,
    ): Int {
        val broken = mutableListOf<Exception>()
        val deleted =
            objects.foldersIn(prefix).sumOf { group ->
                try {
                    clean(GroupId(group))
                } catch (e: Exception) {
                    broken += IllegalStateException("What group $group has below $prefix stays: ${e.message}", e)
                    0
                }
            }
        broken.firstOrNull()?.let { first -> throw first.also { broken.drop(1).forEach(it::addSuppressed) } }
        return deleted
    }

    private fun unnamedParts(
        groupId: GroupId,
        now: Instant,
    ): Int {
        val cutoff = now.minus(properties.orphanGrace)
        val lists = listsOf(groupId)
        // Starts with what is stored, so that lists which name millions of other parts take no memory.
        val unnamed = HashSet<PartSum>()
        saved.eachPart(groupId) { part, storedAt -> if (storedAt.isBefore(cutoff)) unnamed += part }
        lists.forEach { list ->
            saved
                .listAt(list)
                .entries()
                .filterIsInstance<SavedPart>()
                .forEach { unnamed -= it.sum }
        }
        if (properties.dryRun) return unnamed.size
        return unnamed.chunked(PARTS_AT_ONCE).sumOf { parts ->
            deleteParts(groupId, lists, parts.map { "${TemplateKeys.partsOf(groupId)}$it" })
        }
    }

    /** Alone with the group, so no save counts on a part that goes; a list stored since then may name any of them. */
    private fun deleteParts(
        groupId: GroupId,
        lists: Set<String>,
        keys: List<String>,
    ): Int =
        templates.exclusively(groupId) {
            if (lists.containsAll(listsOf(groupId))) {
                objects.deleteAll(keys)
                keys.size
            } else {
                0
            }
        }

    private fun listsOf(groupId: GroupId): Set<String> =
        objects
            .list(TemplateKeys.versionsOf(groupId))
            .map { it.key }
            .filterTo(HashSet()) { it.endsWith(TemplateObjects.MANIFEST_SUFFIX) }

    /** Uploaded modpacks no import job waits for: refused ones, and uploads whose job was never created (D-0273). */
    private fun stagedPacks(now: Instant): Int {
        val waiting =
            jobs
                .findActive()
                .filter { it.kind == JobKinds.TEMPLATE_IMPORT }
                .map { PackKeys.of(it.id) }
                .toSet()
        val orphans =
            objects.list(PackKeys.PREFIX).filter {
                it.key !in waiting && it.lastModified.isBefore(now.minus(properties.orphanGrace))
            }
        return deleteObjects(orphans.map { it.key })
    }

    /** Files whose case was deleted, or whose upload never got as far as its case (D-0363). */
    private fun caseFiles(now: Instant): Int =
        objects
            .list(CaseFileObjects.PREFIX)
            .filter { it.lastModified.isBefore(now.minus(properties.orphanGrace)) }
            .map { it.key }
            .chunked(properties.batchSize)
            .sumOf { keys ->
                val ids = keys.associateWith(CaseFile::idOf)
                val known = caseFiles.known(ids.values.filterNotNull())
                // What no upload of a file named is nothing to delete.
                deleteObjects(keys.filter { ids[it] != null && ids[it] !in known })
            }

    /** Claims of groups that no longer exist at all; soft-deleted groups keep theirs until the purge. */
    private fun orphanVolumeClaims(): Int {
        // Listed first, as the archives are.
        val claims = pods.listVolumeClaims()
        val known = groups.allIds().mapTo(HashSet()) { it.value }
        val orphans = claims.filter { it.metadata.labels?.get(PodLabels.GROUP) !in known }
        if (!properties.dryRun) orphans.forEach { pods.deleteVolumeClaim(it.metadata.name) }
        return orphans.size
    }

    private fun deleteObjects(keys: List<String>): Int {
        if (!properties.dryRun) keys.forEach(objects::delete)
        return keys.size
    }

    // Categories are independent: one failing store must not stop the others.
    private fun category(
        name: String,
        clean: () -> Int,
    ) {
        try {
            val count = clean()
            if (count >
                0
            ) {
                log.info(
                    "Cleanup {} {} items in {}",
                    if (properties.dryRun) "would delete" else "deleted",
                    count,
                    name,
                )
            }
            Counter
                .builder(DELETED_METRIC)
                .tag("category", name)
                .tag("dry-run", properties.dryRun.toString())
                .register(meters)
                .increment(count.toDouble())
        } catch (e: Exception) {
            log.error("Cleanup of {} failed", name, e)
            Counter
                .builder(FAILURES_METRIC)
                .tag("category", name)
                .register(meters)
                .increment()
        }
    }

    private companion object {
        const val RUNTIME_PREFIX = "runtime/"

        /** Deleted within seconds, while a save of the group waits. */
        const val PARTS_AT_ONCE = 1000
        const val DELETED_METRIC = "ogcloud.controller.cleanup.deleted"
        const val FAILURES_METRIC = "ogcloud.controller.cleanup.failures"
    }
}
