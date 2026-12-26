package io.ogwars.cloud.controller.template

import io.ogwars.cloud.controller.leader.LeaderLoop
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.common.IdGenerator
import io.ogwars.cloud.domain.common.madeAt
import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.problem.PlatformProblem
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.ObjectStore
import io.ogwars.cloud.domain.store.ProblemStore
import io.ogwars.cloud.domain.store.TemplateVersionStore
import io.ogwars.cloud.domain.template.TemplateKeys
import io.ogwars.cloud.domain.template.TemplateObjects
import io.ogwars.cloud.domain.template.TemplateSource
import io.ogwars.cloud.domain.template.TemplateVersion
import io.ogwars.cloud.storage.SavedTemplates
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration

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
    private val ids: IdGenerator,
    private val clock: Clock,
) : LeaderLoop {
    private val log = LoggerFactory.getLogger(javaClass)
    private val saved = SavedTemplates(objects)

    override val name = "restored-templates"
    override val interval: Duration = Duration.ofMinutes(1)

    override fun runOnce() {
        if (objects.head(TemplateKeys.RESTORED_MARK) == null) return
        // The rows first: a version is stored before its row, so whatever is registered meanwhile is never missing here.
        // Somebody may still bring a deleted group back.
        val all = (groups.findAll() + groups.findDeleted().map { it.group }).map { it.value }
        val named = all.associateWith { templates.findByGroup(it.id) }
        val stored = objects.list(TemplateKeys.PREFIX).map { it.key }.groupBy { it.substringBeforeLast('/') + "/" }
        val affected =
            named
                .filter { (group, its) ->
                    val there = stored[TemplateKeys.versionsOf(group.id)].orEmpty()
                    val (kept, lost) = its.partition { it.objectKey in there }
                    goBack(group, kept + listOfNotNull(unnamed(group, there, kept)), lost)
                }.keys
        if (affected.isNotEmpty()) {
            val names = affected.joinToString { it.id.value }
            problems.report(PlatformProblem.TEMPLATES_LOST, names, clock.instant(), SHOWN)
        }
        objects.delete(TemplateKeys.RESTORED_MARK)
    }

    /** The newest save of [group] in [stored], added to the database if that has none as new. */
    private fun unnamed(
        group: Group,
        stored: List<String>,
        kept: List<TemplateVersion>,
    ): TemplateVersion? {
        val lists =
            stored.filter {
                it.endsWith(
                    TemplateObjects.MANIFEST_SUFFIX,
                ) && TemplateKeys.belongsTo(group.id, it)
            }
        // Ids sort by when they were made (D-0064).
        val newest = (lists - kept.mapTo(HashSet()) { it.objectKey }).maxOrNull() ?: return null
        return try {
            val madeAt = TemplateKeys.idIn(newest).madeAt()
            if (kept.any { it.createdAt >= madeAt }) return null
            val (sha256, list) = saved.listAt(newest)
            val source = if (list.background) TemplateSource.BACKGROUND else TemplateSource.PUSH
            TemplateVersion(ids.next(), group.id, newest, sha256, list.sizeBytes, source, RESTORE, madeAt)
                .also(templates::add)
        } catch (e: IllegalArgumentException) {
            log.warn("The restored {} is unusable", newest, e)
            null
        }
    }

    /** Whether [group] lost the version it starts from. */
    private fun goBack(
        group: Group,
        kept: List<TemplateVersion>,
        lost: List<TemplateVersion>,
    ): Boolean {
        val lostActive = lost.find { it.id == group.activeTemplateVersionId }
        val newest = kept.maxByOrNull { it.createdAt }
        if (newest == null) {
            // Its rows stay, so that it does not start with an empty world unnoticed.
            if (lostActive != null) log.error("The restore has no template of group {}; upload one", group.id)
            return lostActive != null
        }
        if (lostActive != null && groups.replaceTemplate(group.id, lostActive.id, newest.id)) {
            log.warn("The restore does not have group {}'s template; it goes back to {}", group.id, newest.id)
            groups.find(group.id)?.let { this.versions.publishActive(it.value) }
        }
        lost.forEach { templates.delete(it.id) }
        return lostActive != null
    }

    private companion object {
        val SHOWN: Duration = Duration.ofDays(3)
        val RESTORE = Actor.system("restore")
    }
}
