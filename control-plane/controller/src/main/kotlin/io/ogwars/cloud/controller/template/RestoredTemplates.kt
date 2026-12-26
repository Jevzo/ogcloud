package io.ogwars.cloud.controller.template

import io.ogwars.cloud.controller.leader.LeaderLoop
import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.problem.PlatformProblem
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.ObjectStore
import io.ogwars.cloud.domain.store.ProblemStore
import io.ogwars.cloud.domain.store.TemplateVersionStore
import io.ogwars.cloud.domain.template.TemplateKeys
import io.ogwars.cloud.domain.template.TemplateVersion
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration

/**
 * After a restore the database names versions that were made after the archives' last copy, which nobody has any more.
 * Each group goes back to its newest version that is still there (D-0336), and the lost ones are forgotten. So does a
 * deleted group, which somebody may still bring back.
 */
@Component
class RestoredTemplates(
    private val groups: GroupStore,
    private val templates: TemplateVersionStore,
    private val versions: TemplateVersions,
    private val objects: ObjectStore,
    private val problems: ProblemStore,
    private val clock: Clock,
) : LeaderLoop {
    private val log = LoggerFactory.getLogger(javaClass)

    override val name = "restored-templates"
    override val interval: Duration = Duration.ofMinutes(1)

    override fun runOnce() {
        if (objects.head(TemplateKeys.RESTORED_MARK) == null) return
        // The rows first: an archive is stored before its row, so whatever is registered meanwhile is never missing here.
        val all = (groups.findAll() + groups.findDeleted().map { it.group }).map { it.value }
        val named = all.associateWith { templates.findByGroup(it.id) }
        val stored = objects.list(TemplateKeys.PREFIX).mapTo(HashSet()) { it.key }
        val affected = named.filter { (group, its) -> goBack(group, its.partition { it.objectKey in stored }) }.keys
        if (affected.isNotEmpty()) {
            val names = affected.joinToString { it.id.value }
            problems.report(PlatformProblem.TEMPLATES_LOST, names, clock.instant(), SHOWN)
        }
        objects.delete(TemplateKeys.RESTORED_MARK)
    }

    /** Whether [group] lost the version it starts from. */
    private fun goBack(
        group: Group,
        versions: Pair<List<TemplateVersion>, List<TemplateVersion>>,
    ): Boolean {
        val (kept, lost) = versions
        val lostActive = lost.find { it.id == group.activeTemplateVersionId }
        val newest = kept.maxByOrNull { it.createdAt }
        if (newest == null) {
            // Its rows stay, so that it does not start with an empty world unnoticed.
            if (lostActive != null) log.error("The restore has no template archive of group {}; upload one", group.id)
            return lostActive != null
        }
        if (lostActive != null && groups.replaceTemplate(group.id, lostActive.id, newest.id)) {
            log.warn("The restore has no archive of group {}'s template; it goes back to {}", group.id, newest.id)
            groups.find(group.id)?.let { this.versions.publishActive(it.value) }
        }
        lost.forEach { templates.delete(it.id) }
        return lostActive != null
    }

    private companion object {
        val SHOWN: Duration = Duration.ofDays(3)
    }
}
