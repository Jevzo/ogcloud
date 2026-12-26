package io.ogwars.cloud.controller.jobs

import io.ogwars.cloud.controller.lifecycle.PodEnd
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.group.scaling
import io.ogwars.cloud.domain.job.JobKinds
import io.ogwars.cloud.domain.job.JobState
import io.ogwars.cloud.domain.server.ServerState
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContainAnyOf
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.time.Duration

class RestartJobsTest {
    private val bedwars = group(id = "bedwars", maintenance = true)

    @Test
    fun `a group restart replaces every server in batches`() {
        val j = JobsFixture(listOf(group(id = "lobby"), bedwars))
        val old = List(3) { j.running(bedwars) }
        val job = j.create(JobKinds.GROUP_RESTART, mapOf(JobKinds.GROUP_ID to "bedwars", JobKinds.BATCH_SIZE to "2"))

        val done = j.runToEnd(j.runner(*j.restartHandlers()), job)

        done.state shouldBe JobState.SUCCEEDED
        done.message shouldBe "restarted bedwars"
        val now =
            j.f.servers
                .listByGroup(bedwars.id)
                .map { it.value }
        now.map { it.state }.distinct() shouldBe listOf(ServerState.RUNNING)
        now.size shouldBe 3
        now.map { it.id } shouldNotContainAnyOf old
        j.progress.last().state shouldBe JobState.SUCCEEDED
    }

    @Test
    fun `a running group restart rolls its own group, a queued one none`() {
        val j = JobsFixture(listOf(group(id = "lobby"), bedwars))
        j.running(bedwars)
        val handlers = j.restartHandlers()
        val rolling = RollingGroups(j.jobs, handlers.toList())
        j.create(JobKinds.GROUP_RESTART, mapOf(JobKinds.GROUP_ID to "bedwars"))

        val queued = rolling.current()
        j.runner(*handlers).runOnce()

        queued shouldBe emptySet()
        rolling.current() shouldBe setOf(bedwars.id)
    }

    @Test
    fun `a new leader resumes the restart without repeating finished steps`() {
        val j = JobsFixture(listOf(group(id = "lobby"), bedwars))
        repeat(4) { j.running(bedwars) }
        val job = j.create(JobKinds.GROUP_RESTART, mapOf(JobKinds.GROUP_ID to "bedwars", JobKinds.BATCH_SIZE to "2"))
        val oldLeader = j.runner(*j.restartHandlers())
        repeat(3) {
            oldLeader.runOnce()
            j.settle()
        }

        j.runToEnd(j.runner(*j.restartHandlers()), job).state shouldBe JobState.SUCCEEDED

        j.f.events.transitions
            .count { it.second == ServerState.REQUESTED } shouldBe 8
    }

    @Test
    fun `a replacement that ran and ended again does not fail the restart`() {
        val j = JobsFixture(listOf(group(id = "lobby"), bedwars))
        repeat(2) { j.running(bedwars) }
        val job = j.create(JobKinds.GROUP_RESTART, mapOf(JobKinds.GROUP_ID to "bedwars", JobKinds.BATCH_SIZE to "2"))
        val runner = j.runner(*j.restartHandlers())
        repeat(3) { runner.runOnce() }
        val quick =
            j.f.servers
                .listByGroup(bedwars.id)
                .map { it.value }
                .first { it.state == ServerState.REQUESTED }
        j.start(quick.id, players = 0)
        runner.runOnce()

        j.f.lifecycle.podEnded(quick.id, PodEnd.STOPPED, "its game was short")

        j.runToEnd(runner, job).state shouldBe JobState.SUCCEEDED
    }

    @Test
    fun `servers that end before their turn get no replacement`() {
        val j = JobsFixture(listOf(group(id = "lobby"), bedwars))
        val old = List(3) { j.running(bedwars) }
        val job = j.create(JobKinds.GROUP_RESTART, mapOf(JobKinds.GROUP_ID to "bedwars", JobKinds.BATCH_SIZE to "1"))
        val runner = j.runner(*j.restartHandlers())
        repeat(2) { runner.runOnce() }

        old.drop(1).forEach { j.f.lifecycle.podEnded(it, PodEnd.STOPPED, "its game ended") }

        j.runToEnd(runner, job).state shouldBe JobState.SUCCEEDED
        j.f.servers
            .listByGroup(bedwars.id)
            .size shouldBe 1
    }

    @Test
    fun `a group outside maintenance is not restarted`() {
        val j = JobsFixture(listOf(group(id = "lobby"), bedwars.copy(maintenance = false)))
        val job = j.create(JobKinds.GROUP_RESTART, mapOf(JobKinds.GROUP_ID to "bedwars"))

        val done = j.runToEnd(j.runner(*j.restartHandlers()), job)

        done.state shouldBe JobState.FAILED
        done.message shouldContain "maintenance"
    }

    @Test
    fun `a STATIC server is stopped before its replacement starts`() {
        val smp = group(GroupType.STATIC, id = "smp", maintenance = true)
        val j = JobsFixture(listOf(group(id = "lobby"), smp))
        j.running(smp)
        val job = j.create(JobKinds.GROUP_RESTART, mapOf(JobKinds.GROUP_ID to "smp"))

        j.runToEnd(j.runner(*j.restartHandlers()), job).state shouldBe JobState.SUCCEEDED

        val order =
            j.f.events.transitions.map { it.second }.filter {
                it == ServerState.STOPPED ||
                    it == ServerState.REQUESTED
            }
        order shouldBe listOf(ServerState.REQUESTED, ServerState.STOPPED, ServerState.REQUESTED)
    }

    @Test
    fun `a restart waits while a STATIC server saves its world and while its successor waits for that (D-0323)`() {
        val smp = group(GroupType.STATIC, id = "smp", maintenance = true)
        val j = JobsFixture(listOf(group(id = "lobby"), smp))
        val old = j.running(smp)
        val job = j.create(JobKinds.GROUP_RESTART, mapOf(JobKinds.GROUP_ID to "smp"))
        val runner = j.runner(*j.restartHandlers())
        while (j.f.state(old) != ServerState.STOPPING) runner.runOnce()

        j.f.clock.advance(Duration.ofMinutes(11))
        runner.runOnce()
        j.settle()
        repeat(3) { runner.runOnce() }
        j.f.servers
            .listByGroup(smp.id)
            .map { it.value.state } shouldBe listOf(ServerState.REQUESTED)
        j.f.clock.advance(j.f.properties.timeouts.untilRunning + Duration.ofMinutes(9))
        runner.runOnce()

        j.jobs.find(job)?.state shouldBe JobState.RUNNING
        j.runToEnd(runner, job).state shouldBe JobState.SUCCEEDED
    }

    @Test
    fun `a restart waits while a STATIC server's successor fetches the world`() {
        val smp = group(GroupType.STATIC, id = "smp", maintenance = true)
        val j = JobsFixture(listOf(group(id = "lobby"), smp))
        j.running(smp)
        val job = j.create(JobKinds.GROUP_RESTART, mapOf(JobKinds.GROUP_ID to "smp"))
        val runner = j.runner(*j.restartHandlers())

        fun successor() =
            j.f.servers
                .listByGroup(smp.id)
                .map { it.value }
                .find { it.state == ServerState.REQUESTED }
        while (successor() == null) {
            runner.runOnce()
            j.f.servers
                .listByGroup(smp.id)
                .filter { it.value.state == ServerState.STOPPING }
                .forEach { j.f.lifecycle.podEnded(it.value.id, PodEnd.STOPPED, "pod deleted") }
        }
        val id = requireNotNull(successor()).id
        j.f.lifecycle.podCreated(id)

        j.f.clock.advance(Duration.ofHours(5))
        runner.runOnce()
        j.jobs.find(job)?.state shouldBe JobState.RUNNING

        // From here on it takes no longer than any other server.
        j.f.lifecycle.podStarted(id, "10.42.0.7")
        j.f.clock.advance(j.f.properties.timeouts.untilRunning + Duration.ofMinutes(11))
        runner.runOnce()
        j.jobs.find(job)?.message shouldContain "did not start within"
    }

    @Test
    fun `a rollout waits as long as a group gives its players to leave`() {
        val arena = group(id = "arena").copy(drainTimeout = Duration.ofHours(3))
        val j = JobsFixture(listOf(group(id = "lobby"), arena))
        val old = j.running(arena, players = 5)
        val job = j.create(JobKinds.BUNDLE_ROLLOUT, mapOf(JobKinds.PROFILE_ID to arena.profileId))
        val runner = j.runner(BundleRolloutJob(j.f.groupStore, j.roll))
        while (j.f.state(old) != ServerState.DRAINING) {
            runner.runOnce()
            j.settle()
        }

        j.f.clock.advance(Duration.ofHours(3))
        runner.runOnce()
        j.jobs.find(job)?.state shouldBe JobState.RUNNING
        j.f.lifecycle.stopNow(old, JobsFixture.ADMIN, "drained")

        j.runToEnd(runner, job).state shouldBe JobState.SUCCEEDED
    }

    @Test
    fun `a restart waits for an old server whose record was lost, and stops it again once it is back`() {
        val j = JobsFixture(listOf(group(id = "lobby"), bedwars))
        val old = j.running(bedwars)
        val pod = j.podOf(old)
        val record = j.f.server(old)
        val job = j.create(JobKinds.GROUP_RESTART, mapOf(JobKinds.GROUP_ID to "bedwars"))
        val runner = j.runner(*j.restartHandlers())
        while (j.f.state(old) != ServerState.STOPPING) {
            runner.runOnce()
            if (j.f.state(old) == ServerState.RUNNING) j.settle()
        }

        // Kubernetes never heard of the stop either.
        j.forget(old)
        j.f.pods.deleted
            .clear()
        repeat(3) { runner.runOnce() }
        j.jobs
            .find(job)
            ?.message
            .orEmpty() shouldContain "waiting for 1 old server to stop"
        j.f.servers.create(record)
        runner.runOnce()
        j.f.state(old) shouldBe ServerState.STOPPING
        j.f.pods.deleted
            .map { it.first } shouldContainExactly listOf(pod.metadata.name)

        j.runToEnd(runner, job).state shouldBe JobState.SUCCEEDED
    }

    // A Valkey failover loses records, and the reconciler brings them back a little later.
    @Test
    fun `a server whose record is lost when its turn comes is replaced all the same`() {
        val j = JobsFixture(listOf(group(id = "lobby"), bedwars))
        val old = List(2) { j.running(bedwars) }
        old.forEach(j::podOf)
        val payload = mapOf(JobKinds.GROUP_ID to "bedwars", JobKinds.BATCH_SIZE to "1")
        val job = j.create(JobKinds.GROUP_RESTART, payload)
        val lost = old.map(j.f::server)
        // One before the restart lists the servers, the other while it waits in the queue.
        j.forget(old.first())
        val runner = j.runner(*j.restartHandlers())
        runner.runOnce()
        j.forget(old.last())
        runner.runOnce()
        lost.forEach(j.f.servers::create)

        j.runToEnd(runner, job).state shouldBe JobState.SUCCEEDED

        val left =
            j.f.servers
                .listByGroup(bedwars.id)
                .map { it.value.id }
        left.size shouldBe 2
        left shouldNotContainAnyOf old
    }

    @Test
    fun `a replacement whose record is lost while it starts is waited for`() {
        val j = JobsFixture(listOf(group(id = "lobby"), bedwars))
        val old = j.running(bedwars)
        val job = j.create(JobKinds.GROUP_RESTART, mapOf(JobKinds.GROUP_ID to "bedwars"))
        val runner = j.runner(*j.restartHandlers())

        fun replacement() =
            j.f.servers
                .listByGroup(bedwars.id)
                .map { it.value }
                .find { it.id != old }
        while (replacement() == null) runner.runOnce()
        val record = checkNotNull(replacement())
        j.f.lifecycle.podCreated(record.id)
        j.podOf(record.id)
        val prepared = j.f.server(record.id)
        j.forget(record.id)

        repeat(3) { runner.runOnce() }

        j.jobs.find(job)?.state shouldBe JobState.RUNNING
        j.f.servers.create(prepared)
        j.f.lifecycle.podStarted(record.id, "10.42.0.7")
        j.f.lifecycle.heartbeat(record.id, 0, maxPlayers = 50, at = j.f.clock.instant())
        j.runToEnd(runner, job).state shouldBe JobState.SUCCEEDED
    }

    @Test
    fun `a replacement that crashes fails the job`() {
        val j = JobsFixture(listOf(group(id = "lobby"), bedwars))
        val old = j.running(bedwars)
        val job = j.create(JobKinds.GROUP_RESTART, mapOf(JobKinds.GROUP_ID to "bedwars"))
        val replacements = {
            j.f.servers
                .listByGroup(bedwars.id)
                .map { it.value.id }
                .filter { it != old }
                .toSet()
        }

        val done = j.runToEnd(j.runner(*j.restartHandlers()), job, failing = replacements)

        done.state shouldBe JobState.FAILED
        done.message shouldContain "servers of bedwars did not start: "
        j.f.servers
            .get(old)
            ?.value
            ?.state shouldBe ServerState.RUNNING
    }

    @Test
    fun `a restart gives up as soon as the group is paused`() {
        val j = JobsFixture(listOf(group(id = "lobby"), bedwars))
        val old = j.running(bedwars)
        val job = j.create(JobKinds.GROUP_RESTART, mapOf(JobKinds.GROUP_ID to "bedwars"))
        val runner = j.runner(*j.restartHandlers())
        while (j.jobs
                .find(job)
                ?.message
                .orEmpty()
                .contains("replacement")
                .not()
        ) {
            runner.runOnce()
        }

        j.f.failures.pause(bedwars.id)
        runner.runOnce()

        val done = j.jobs.find(job)
        done?.state shouldBe JobState.FAILED
        done?.message.orEmpty() shouldContain "the group is paused"
        j.f.state(old) shouldBe ServerState.RUNNING
    }

    /** On Hetzner a replacement may have to wait for a new node first (D-0302). */
    @Test
    fun `a replacement gets as long to start as any server`() {
        val j = JobsFixture(listOf(group(id = "lobby"), bedwars))
        val old = j.running(bedwars)
        val job = j.create(JobKinds.GROUP_RESTART, mapOf(JobKinds.GROUP_ID to "bedwars"))
        val runner = j.runner(*j.restartHandlers())
        val message = {
            j.jobs
                .find(job)
                ?.message
                .orEmpty()
        }
        while ("replacement" !in message()) runner.runOnce()

        j.f.clock.advance(j.f.properties.timeouts.untilRunning)
        runner.runOnce()
        val stillWaiting = j.jobs.find(job)?.state
        j.f.clock.advance(JobsFixture.TICK)
        runner.runOnce()

        stillWaiting shouldBe JobState.RUNNING
        j.jobs.find(job)?.state shouldBe JobState.FAILED
        j.f.state(old) shouldBe ServerState.RUNNING
    }

    @Test
    fun `a network restart goes proxies first, then the default group, then the rest`() {
        val proxy = group(GroupType.PROXY, id = "proxy")
        val lobby = group(id = "lobby", scaling = scaling(min = 1))
        val j = JobsFixture(listOf(proxy, lobby, bedwars), maintenance = true)
        listOf(bedwars, lobby, proxy).forEach { j.running(it) }
        j.f.events.requestedGroups
            .clear()
        val job = j.create(JobKinds.NETWORK_RESTART)

        j.runToEnd(j.runner(*j.restartHandlers()), job).state shouldBe JobState.SUCCEEDED

        j.f.events.requestedGroups
            .map { it.value } shouldContainExactly listOf("proxy", "lobby", "bedwars")
    }

    @Test
    fun `the batch size holds from the first batch on`() {
        val j = JobsFixture(listOf(group(id = "lobby"), bedwars))
        val old = List(3) { j.running(bedwars) }.toSet()
        val job = j.create(JobKinds.GROUP_RESTART, mapOf(JobKinds.GROUP_ID to "bedwars", JobKinds.BATCH_SIZE to "1"))
        val runner = j.runner(*j.restartHandlers())
        var mostAtOnce = 0

        repeat(40) {
            runner.runOnce()
            val pending =
                j.f.servers.listByGroup(bedwars.id).map { it.value }.count {
                    it.id !in old &&
                        it.state != ServerState.RUNNING
                }
            mostAtOnce = maxOf(mostAtOnce, pending)
            j.settle()
        }

        j.jobs.find(job)?.state shouldBe JobState.SUCCEEDED
        mostAtOnce shouldBe 1
    }

    @Test
    fun `a STATIC replacement started by someone else is adopted instead of starting a second server`() {
        val smp = group(GroupType.STATIC, id = "smp", maintenance = true)
        val j = JobsFixture(listOf(group(id = "lobby"), smp))
        j.running(smp)
        val job = j.create(JobKinds.GROUP_RESTART, mapOf(JobKinds.GROUP_ID to "smp"))
        val runner = j.runner(*j.restartHandlers())
        repeat(3) {
            runner.runOnce()
            j.settle()
        }
        val startedByAutoscaler = j.running(smp)

        j.runToEnd(runner, job).state shouldBe JobState.SUCCEEDED

        j.f.servers
            .listByGroup(smp.id)
            .map { it.value.id } shouldContainExactly listOf(startedByAutoscaler)
    }

    @Test
    fun `only one restart runs at a time`() {
        val j = JobsFixture(listOf(group(id = "lobby"), bedwars))
        j.running(bedwars)
        val first = j.create(JobKinds.GROUP_RESTART, mapOf(JobKinds.GROUP_ID to "bedwars"))
        val second = j.create(JobKinds.GROUP_RESTART, mapOf(JobKinds.GROUP_ID to "bedwars"))
        val runner = j.runner(*j.restartHandlers())

        runner.runOnce()

        j.jobs.find(first)?.state shouldBe JobState.RUNNING
        j.jobs.find(second)?.state shouldBe JobState.QUEUED
    }
}
