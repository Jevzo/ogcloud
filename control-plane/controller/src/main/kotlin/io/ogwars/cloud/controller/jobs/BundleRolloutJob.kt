package io.ogwars.cloud.controller.jobs

import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.job.Job
import io.ogwars.cloud.domain.job.JobKinds
import io.ogwars.cloud.domain.store.GroupStore
import org.springframework.stereotype.Component

/**
 * Replaces the servers of a profile whose bundle changed; servers drain first, so players are not kicked. When a group
 * does not come back, the others still finish, and the job then fails and names it (D-0300).
 */
@Component
class BundleRolloutJob(
    private val groups: GroupStore,
    private val roll: RollingRestart,
) : JobHandler {
    override val kind = JobKinds.BUNDLE_ROLLOUT

    override fun step(job: Job): JobStep {
        val profileId = job.payload[JobKinds.PROFILE_ID] ?: return JobStep.Failed("payload has no profileId")
        // Two phases, since a STATIC group makes its whole phase stop first (RollingRestart). Either may be empty.
        val (static, dynamic) = groupsOf(profileId).partition { it.type == GroupType.STATIC }
        val phases = listOf(dynamic, static).map { groups -> groups.map { it.id } }
        val options =
            RollOptions(
                job.createdBy,
                job.payload[JobKinds.BATCH_SIZE]?.toIntOrNull() ?: JobKinds.DEFAULT_BATCH_SIZE,
                graceful = true,
                passBrokenGroups = true,
            )
        return when (val result = roll.step(phases, job.progress, options)) {
            is RollResult.Running -> JobStep.Continue(result.state, result.completedPhases, phases.size, result.message)
            RollResult.Finished -> JobStep.Succeeded("servers of $profileId run the new bundle")
            is RollResult.Failed -> JobStep.Failed(result.reason)
        }
    }

    override fun rolledGroups(job: Job): Set<GroupId> =
        job.payload[JobKinds.PROFILE_ID]
            ?.let(::groupsOf)
            .orEmpty()
            .mapTo(mutableSetOf()) { it.id } - roll.brokenGroups(job.progress)

    private fun groupsOf(profileId: String): List<Group> =
        groups
            .findAll()
            .map { it.value }
            .filter { it.profileId == profileId }
            .sortedBy { it.id.value }
}
