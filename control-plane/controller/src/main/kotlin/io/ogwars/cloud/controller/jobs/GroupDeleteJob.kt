package io.ogwars.cloud.controller.jobs

import io.ogwars.cloud.controller.kube.PodGateway
import io.ogwars.cloud.controller.lifecycle.LifecycleService
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.job.Job
import io.ogwars.cloud.domain.job.JobKinds
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.ServerStateStore
import org.springframework.stereotype.Component

/** Stops a soft-deleted group's servers and reports when none are left; the cleanup loop purges it later (D-0043). */
@Component
class GroupDeleteJob(
    private val groups: GroupStore,
    private val servers: ServerStateStore,
    private val pods: PodGateway,
    private val lifecycle: LifecycleService,
) : JobHandler {
    override val kind = JobKinds.GROUP_DELETE

    override fun step(job: Job): JobStep {
        val id =
            job.payload[JobKinds.GROUP_ID]?.let(GroupId::parseOrNull)
                ?: return JobStep.Failed("payload has no valid groupId")
        // Its servers are the restored group's again, and so are the ones started since.
        if (groups.find(id) != null) return JobStep.Succeeded("group $id was restored")
        val remaining = servers.listByGroup(id).map { it.value }
        if (remaining.isEmpty()) {
            val running = pods.unrecorded(id, emptySet()).size
            if (running == 0) return JobStep.Succeeded("group $id has no servers left")
            // Without a record nothing here can stop them; the reconciler ends pods of groups that are gone.
            val message = "waiting for ${counted(running, "pod")} to end"
            return JobStep.Continue(job.progress, completedSteps = 0, totalSteps = 1, message)
        }
        // Stopping ones too: the delete of their pod may have failed, and deleting again is harmless.
        remaining.forEach { lifecycle.stopNow(it.id, job.createdBy, "group deleted") }
        return JobStep.Continue(job.progress, completedSteps = 0, totalSteps = 1, "stopping ${remaining.size} servers")
    }
}
