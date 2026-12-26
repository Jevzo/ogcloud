package io.ogwars.cloud.controller.jobs

import io.ogwars.cloud.controller.TestValkey
import io.ogwars.cloud.controller.lifecycle.AutoscalerLoop
import io.ogwars.cloud.controller.lifecycle.LifecycleFixture
import io.ogwars.cloud.controller.lifecycle.PodEnd
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.job.Job
import io.ogwars.cloud.domain.job.JobState
import io.ogwars.cloud.domain.network.RestartPlanner
import io.ogwars.cloud.domain.runtime.RuntimeProfile
import io.ogwars.cloud.domain.scaling.Autoscaler
import io.ogwars.cloud.domain.server.ServerState
import io.ogwars.cloud.livestate.ValkeyScalingCooldownStore
import io.ogwars.cloud.persistence.JdbcJobStore
import io.ogwars.cloud.persistence.JdbcScalingLogStore
import io.ogwars.cloud.persistence.JsonCodec
import io.ogwars.cloud.persistence.TestDatabase
import io.fabric8.kubernetes.api.model.Pod
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import java.time.Duration
import java.util.UUID

/** Jobs on PostgreSQL and the lifecycle on Valkey; [settle] plays Kubernetes and the plugins between ticks. */
class JobsFixture(
    groups: List<Group>,
    maintenance: Boolean = false,
) {
    val f = LifecycleFixture(groups, maintenance = maintenance)
    val jobs = JdbcJobStore(TestDatabase.jdbc, JsonCodec())
    val progress = mutableListOf<Job>()
    val roll =
        RollingRestart(
            f.servers,
            f.groupStore,
            f.failures,
            f.lifecycle,
            { UUID.randomUUID() },
            f.properties,
            f.pods,
            f.podSettings,
            f.clock,
        )

    init {
        // Every test sees only its own jobs.
        TestDatabase.jdbc.sql("delete from jobs").update()
    }

    fun runner(vararg handlers: JobHandler) =
        JobRunner(jobs, handlers.toList(), {
            progress += it
        }, f.clock, SimpleMeterRegistry())

    /** The autoscaler on the same stores, seeing the groups that [handlers]' running jobs roll. */
    fun autoscaler(vararg handlers: JobHandler) =
        AutoscalerLoop(
            f.servers,
            f.groupStore,
            f.network,
            ValkeyScalingCooldownStore(TestValkey.connection),
            f.failures,
            RollingGroups(jobs, handlers.toList()),
            f.pods::list,
            Autoscaler(),
            f.lifecycle,
            JdbcScalingLogStore(TestDatabase.jdbc),
            f.events,
            { UUID.randomUUID() },
            f.properties,
            f.clock,
            SimpleMeterRegistry(),
        )

    fun groupDelete() = GroupDeleteJob(f.groupStore, f.servers, f.pods, f.lifecycle)

    fun restartHandlers() =
        arrayOf(
            GroupRestartJob(roll, f.groupStore, RestartPlanner()),
            NetworkRestartJob(roll, f.groupStore, f.network, RestartPlanner()),
        )

    fun create(
        kind: String,
        payload: Map<String, String> = emptyMap(),
    ): UUID {
        val id = UUID.randomUUID()
        jobs.create(Job(id, kind, JobState.QUEUED, payload, emptyMap(), 0, 0, "", ADMIN, f.clock.instant()))
        return id
    }

    fun running(
        group: Group,
        players: Int = 0,
    ): UUID = f.request(group).also { start(it, players) }

    /** Requested servers come up, stopping ones go away; [failing] servers crash before they run. */
    fun settle(failing: Set<UUID> = emptySet()) {
        f.servers.listAll().map { it.value }.forEach { server ->
            when {
                server.id in failing && server.state == ServerState.REQUESTED -> {
                    f.lifecycle.podCreated(server.id)
                    f.lifecycle.podEnded(server.id, PodEnd.FAILED, "crashed")
                }

                server.state == ServerState.REQUESTED -> {
                    start(server.id, players = 0)
                }

                server.state == ServerState.STOPPING -> {
                    f.lifecycle.podEnded(server.id, PodEnd.STOPPED, "pod deleted")
                }

                else -> {}
            }
        }
    }

    /** Ticks [runner] until [job] finishes; [between] runs after each tick's settling, as other leader loops do. */
    fun runToEnd(
        runner: JobRunner,
        job: UUID,
        failing: () -> Set<UUID> = { emptySet() },
        between: () -> Unit = {},
    ): Job {
        repeat(MAX_TICKS) {
            runner.runOnce()
            val current = jobs.find(job) ?: error("job vanished")
            if (current.state.isFinished) return current
            settle(failing())
            between()
            f.clock.advance(TICK)
        }
        error("Job $job did not finish within $MAX_TICKS ticks")
    }

    fun start(
        id: UUID,
        players: Int,
    ) {
        f.lifecycle.podCreated(id)
        f.lifecycle.podStarted(id, "10.42.0.7")
        f.lifecycle.heartbeat(id, players, maxPlayers = 50, at = f.clock.instant())
    }

    /** The pod of a running server, which goes on whatever Valkey holds of it. */
    fun podOf(id: UUID): Pod {
        val server = f.server(id)
        val group = checkNotNull(f.groupStore.find(server.groupId)).value
        val profile = checkNotNull(RuntimeProfile.find(group.profileId))
        val pod = f.builder.pod(server, group, profile, group.id)
        pod.metadata.creationTimestamp = server.startedAt.toString()
        f.pods.create(pod)
        return pod
    }

    fun forget(id: UUID) = f.servers.delete(f.server(id))

    companion object {
        val ADMIN = Actor.system("test-admin")
        private const val MAX_TICKS = 100

        /** Time that passes between two ticks of the runner, so waits such as the secret propagation end. */
        val TICK: Duration = Duration.ofSeconds(5)
    }
}
