package io.ogwars.cloud.controller.template

import io.ogwars.cloud.controller.config.BackupProperties
import io.ogwars.cloud.controller.kube.PodGateway
import io.ogwars.cloud.controller.kube.PodSpecBuilder
import io.ogwars.cloud.controller.leader.LeaderLoop
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.common.IdGenerator
import io.ogwars.cloud.domain.common.madeAt
import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.problem.PlatformProblem
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.ObjectStore
import io.ogwars.cloud.domain.store.ProblemStore
import io.ogwars.cloud.domain.store.TemplateVersionStore
import io.ogwars.cloud.domain.template.TemplateKeys
import io.ogwars.cloud.domain.template.TemplateObjects
import io.ogwars.cloud.domain.template.TemplateSource
import io.ogwars.cloud.domain.template.TemplateVersion
import io.ogwars.cloud.storage.SavedSummary
import io.ogwars.cloud.storage.SavedTemplates
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.io.InputStream
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * After a restore the database names versions that were made after the templates' last copy, which nobody has any more.
 * Each group goes back to its newest version that is still there (D-0336), and the lost ones are forgotten. That may be a
 * background save the database no longer names, since the next one had replaced it: its list says all that its row did.
 */
@Component
class RestoredTemplates(
    private val groups: GroupStore,
    private val templates: TemplateVersionStore,
    private val versions: TemplateVersions,
    private val objects: ObjectStore,
    private val problems: ProblemStore,
    private val pods: PodGateway,
    private val backups: BackupProperties,
    private val ids: IdGenerator,
    private val clock: Clock,
) : LeaderLoop {
    private val log = LoggerFactory.getLogger(javaClass)
    private val saved = SavedTemplates(objects)

    override val name = "restored-templates"
    override val interval: Duration = Duration.ofMinutes(1)

    override fun runOnce() {
        forgetReplaced()
        if (objects.head(TemplateKeys.RESTORED_MARK) == null) return
        // The rows first: a version is stored before its row, so whatever is registered meanwhile is never missing here.
        // Somebody may still bring a deleted group back.
        val all = allGroups()
        val named = all.associateWith { templates.findByGroup(it.id) }
        val stored = objects.list(TemplateKeys.PREFIX).map { it.key }.groupBy { it.substringBeforeLast('/') + "/" }
        val done =
            named.map { (group, versions) ->
                try {
                    compare(group, versions, stored[TemplateKeys.versionsOf(group.id)].orEmpty().toSet())
                    true
                } catch (e: Exception) {
                    // One group's trouble must not keep the others from starting; the mark brings it another try.
                    log.error("The restored templates of group {} could not be compared yet", group.id, e)
                    false
                }
            }
        if (!done.all { it }) return
        if (backups.restoredAs.isNotEmpty()) {
            objects.upload(TemplateKeys.comparedMark(backups.restoredAs), InputStream.nullInputStream())
        }
        objects.delete(TemplateKeys.RESTORED_MARK)
    }

    private fun allGroups() = (groups.findAll() + groups.findDeleted().map { it.group }).map { it.value }

    /** Lost versions go once their groups have another template: the cleanup leaves a group that lacks one alone. */
    private fun forgetReplaced() {
        val marks = objects.list(TemplateKeys.LOST_PREFIX).map { it.key }
        if (marks.isEmpty()) return
        val active = allGroups().mapNotNull { it.activeTemplateVersionId }.toSet()
        for (mark in marks) {
            val lost = TemplateKeys.idIn(mark)
            if (lost in active) continue
            // Somebody may have brought it back since.
            if (templates.find(lost)?.let { objects.head(it.objectKey) == null } == true) templates.delete(lost)
            objects.delete(mark)
        }
    }

    private fun compare(
        group: Group,
        versions: List<TemplateVersion>,
        stored: Set<String>,
    ) {
        val (kept, lost) = versions.partition { it.objectKey in stored && isWhole(it) }
        goBack(group, kept + listOfNotNull(unnamed(group, stored - versions.map { it.objectKey }.toSet(), kept)), lost)
    }

    /** Whether a server can be made of [version], whose object is stored. */
    private fun isWhole(version: TemplateVersion): Boolean =
        !version.isInParts || summaryOf(version.groupId, version.objectKey) != null

    /** What the list at [objectKey] says; null if it or one of its parts is no good. */
    private fun summaryOf(
        groupId: GroupId,
        objectKey: String,
    ): Pair<String, SavedSummary>? =
        try {
            val list = saved.listAt(objectKey)
            val summary = list.summary()
            val missing = saved.missingParts(groupId, summary.parts)
            if (missing > 0) log.warn("The restored {} lacks {} of its parts", objectKey, missing)
            if (missing > 0) null else list.sha256 to summary
        } catch (e: IllegalArgumentException) {
            log.warn("The restored {} is unusable", objectKey, e)
            null
        }

    /** The newest save of [group] among [unnamed], added to the database if that has none as new. */
    private fun unnamed(
        group: Group,
        unnamed: Set<String>,
        kept: List<TemplateVersion>,
    ): TemplateVersion? {
        val newestKept = kept.maxOfOrNull { it.createdAt } ?: Instant.MIN
        return unnamed
            .filter { it.endsWith(TemplateObjects.MANIFEST_SUFFIX) && TemplateKeys.belongsTo(group.id, it) }
            // Ids sort by when they were made (D-0064).
            .sortedDescending()
            .asSequence()
            .map { it to TemplateKeys.idIn(it).madeAt() }
            .takeWhile { (_, madeAt) -> madeAt > newestKept }
            .firstNotNullOfOrNull { (key, madeAt) ->
                summaryOf(group.id, key)?.let { (sha256, list) ->
                    val source = if (list.background) TemplateSource.BACKGROUND else TemplateSource.PUSH
                    TemplateVersion(ids.next(), group.id, key, sha256, list.sizeBytes, source, FOUND, madeAt)
                }
            }?.also(templates::add)
    }

    private fun goBack(
        group: Group,
        kept: List<TemplateVersion>,
        lost: List<TemplateVersion>,
    ) {
        val lostActive = lost.find { it.id == group.activeTemplateVersionId }
        val newest = kept.maxByOrNull { it.createdAt }
        // A newer one in storage means that the database went back further than the volume did.
        val isNewest = lostActive != null && (newest == null || newest.createdAt <= lostActive.createdAt)
        if (lostActive != null && isNewest && isOnVolume(group, lostActive)) {
            log.warn("No backup has the template of group {}, but the group's volume does, so it stays", group.id)
            objects.upload(TemplateKeys.lostMark(lostActive.id), InputStream.nullInputStream())
            (lost - lostActive).forEach { templates.delete(it.id) }
            return
        }
        // Before its row goes, which says that there was one.
        if (lostActive != null) report(group.id)
        if (newest == null) {
            // Its rows stay, so that it does not start with an empty world unnoticed.
            if (lostActive != null) log.error("The restore has no template of group {}; upload one", group.id)
            return
        }
        if (lostActive != null && groups.replaceTemplate(group.id, lostActive.id, newest.id)) {
            log.warn("The restore does not have group {}'s template; it goes back to {}", group.id, newest.id)
            versions.publishActive(group.id)
        }
        lost.forEach { templates.delete(it.id) }
    }

    /**
     * Whether the volume of [group] still holds the lost [save] its server made: any older version would replace a world
     * that is there. A cluster restored from nothing has made its volumes since.
     */
    private fun isOnVolume(
        group: Group,
        save: TemplateVersion,
    ): Boolean {
        if (group.type != GroupType.STATIC || !save.isSave) return false
        val volume = pods.listVolumeClaims().find { it.metadata.name == PodSpecBuilder.staticClaimName(group.id) }
        return volume != null && Instant.parse(volume.metadata.creationTimestamp) < save.createdAt
    }

    /** Adds [groupId] to those that lost the version they started from. */
    private fun report(groupId: GroupId) {
        val named = problems.standing().find { it.problem == PlatformProblem.TEMPLATES_LOST }?.detail
        val all = (named.orEmpty().split(SEPARATOR).filter { it.isNotEmpty() } + groupId.value).toSortedSet()
        problems.report(PlatformProblem.TEMPLATES_LOST, all.joinToString(SEPARATOR), clock.instant(), SHOWN)
    }

    companion object {
        /** Who adds the saves that are stored and have no row. */
        val FOUND = Actor.system("restore")
        private val SHOWN: Duration = Duration.ofDays(3)
        private const val SEPARATOR = ", "
    }
}
