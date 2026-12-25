package io.ogwars.cloud.controller.jobs

import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.group.scaling
import io.ogwars.cloud.domain.job.JobKinds
import io.ogwars.cloud.domain.job.JobState
import io.ogwars.cloud.domain.server.ServerState
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.support.StaticListableBeanFactory
import java.time.Duration

class OtherJobsTest {
    @Test
    fun `a group delete stops the group's servers and ends when none are left`() {
        val bedwars = group(id = "bedwars")
        val j = JobsFixture(listOf(group(id = "lobby"), bedwars))
        repeat(2) { j.running(bedwars, players = 3) }
        val job = j.create(JobKinds.GROUP_DELETE, mapOf(JobKinds.GROUP_ID to "bedwars"))

        j.runToEnd(j.runner(GroupDeleteJob(j.f.servers, j.f.lifecycle)), job).state shouldBe JobState.SUCCEEDED

        j.f.servers.listByGroup(bedwars.id) shouldBe emptyList()
    }

    @Test
    fun `a rotation adds a token, rolls the proxies, then removes the old token`() {
        val proxy = group(GroupType.PROXY, id = "proxy")
        val j = JobsFixture(listOf(group(id = "lobby"), proxy))
        val oldProxy = j.running(proxy)
        val infisical = FakeTokenSource(mutableListOf("old-token"))
        val job = j.create(JobKinds.FORWARDING_ROTATE)
        val rotation =
            ForwardingRotationJob(
                provider(infisical),
                { infisical.tokens() },
                { "new-token" },
                j.f.groupStore,
                j.roll,
                j.f.clock,
            )
        val rolling = RollingGroups(j.jobs, listOf(rotation))
        val rolled = mutableSetOf<GroupId>()

        val done = j.runToEnd(j.runner(rotation), job, between = { rolled += rolling.current() })

        done.state shouldBe JobState.SUCCEEDED
        rolled shouldBe setOf(proxy.id)
        infisical.tokens() shouldContainExactly listOf("new-token")
        j.f.servers.get(oldProxy) shouldBe null
        j.f.servers
            .listByGroup(proxy.id)
            .map { it.value.state } shouldBe listOf(ServerState.RUNNING)
        done.progress.values.none { "token" in it } shouldBe true
    }

    @Test
    fun `proxies are rolled only after mounted secrets had time to refresh`() {
        val proxy = group(GroupType.PROXY, id = "proxy")
        val j = JobsFixture(listOf(group(id = "lobby"), proxy))
        val oldProxy = j.running(proxy)
        val infisical = FakeTokenSource(mutableListOf("old-token"))
        j.create(JobKinds.FORWARDING_ROTATE)
        val runner =
            j.runner(
                ForwardingRotationJob(provider(infisical), {
                    infisical.tokens()
                }, { "new-token" }, j.f.groupStore, j.roll, j.f.clock),
            )
        repeat(4) { runner.runOnce() }

        j.f.servers
            .get(oldProxy)
            ?.value
            ?.state shouldBe ServerState.RUNNING
        j.f.clock.advance(Duration.ofMinutes(2))
        // Propagation ends, then the roll starts the phase, plans the replacement and requests it.
        repeat(4) { runner.runOnce() }
        (
            j.f.servers
                .listByGroup(proxy.id)
                .size > 1
        ) shouldBe true
    }

    @Test
    fun `a graceful roll stops an old server again after the autoscaler brought it back`() {
        val proxy = group(GroupType.PROXY, id = "proxy")
        val j = JobsFixture(listOf(group(id = "lobby"), proxy))
        val old = j.running(proxy, players = 4)
        val job = j.create(JobKinds.BUNDLE_ROLLOUT, mapOf(JobKinds.PROFILE_ID to "velocity-4.3.0"))
        val runner = j.runner(BundleRolloutJob(j.f.groupStore, j.roll))
        repeat(6) {
            runner.runOnce()
            j.settle()
        }
        j.f.servers
            .get(old)
            ?.value
            ?.state shouldBe ServerState.DRAINING

        j.f.lifecycle.undrain(old, JobsFixture.ADMIN, "load")
        runner.runOnce()

        j.f.servers
            .get(old)
            ?.value
            ?.state shouldBe ServerState.DRAINING
        j.jobs.find(job)?.state shouldBe JobState.RUNNING
    }

    @Test
    fun `a rotation resumed after adding the token adopts it instead of adding another`() {
        val j = JobsFixture(listOf(group(id = "lobby")))
        val infisical = FakeTokenSource(mutableListOf("old-token"))
        var generated = 0
        val rotation =
            ForwardingRotationJob(
                provider(infisical),
                { infisical.tokens() },
                { "new-${++generated}" },
                j.f.groupStore,
                j.roll,
                j.f.clock,
            )
        val job = j.create(JobKinds.FORWARDING_ROTATE)
        val runner = j.runner(rotation)
        runner.runOnce()
        infisical.add("new-0")

        j.runToEnd(runner, job).state shouldBe JobState.SUCCEEDED

        generated shouldBe 0
        infisical.tokens() shouldContainExactly listOf("new-0")
    }

    @Test
    fun `a rotation outlasts the 15 minutes Infisical may still serve the old tokens`() {
        val j = JobsFixture(listOf(group(id = "lobby")))
        val infisical = FakeTokenSource(mutableListOf("old-token"))
        var cached: List<String>? = infisical.tokens()
        val rotation =
            ForwardingRotationJob(
                provider(infisical),
                { cached ?: infisical.tokens() },
                { "new-token" },
                j.f.groupStore,
                j.roll,
                j.f.clock,
            )
        val job = j.create(JobKinds.FORWARDING_ROTATE)
        val runner = j.runner(rotation)
        // Records the old token and adds the new one; the operator reads once a minute, so it sees it after 16.
        repeat(2) { runner.runOnce() }
        repeat(16) {
            j.f.clock.advance(Duration.ofMinutes(1))
            runner.runOnce()
        }
        cached = null

        j.runToEnd(runner, job).state shouldBe JobState.SUCCEEDED

        infisical.tokens() shouldContainExactly listOf("new-token")
    }

    @Test
    fun `without a token source a rotation fails with a reason`() {
        val j = JobsFixture(listOf(group(id = "lobby")))
        val job = j.create(JobKinds.FORWARDING_ROTATE)
        val rotation =
            ForwardingRotationJob(StaticListableBeanFactory().getBeanProvider(ForwardingTokenSource::class.java), {
                emptyList()
            }, { "x" }, j.f.groupStore, j.roll, j.f.clock)

        val done = j.runToEnd(j.runner(rotation), job)

        done.state shouldBe JobState.FAILED
        done.message shouldContain "Infisical"
    }

    @Test
    fun `the autoscaler does not drain a group's replacement while a rollout runs`() {
        // At its maximum of one server, the replacement is the group's surplus until the roll stops the old one.
        val single = group(id = "legacy", scaling = scaling(min = 1, max = 1, players = 10))
        val j = JobsFixture(listOf(single))
        val old = j.running(single)
        val rollout = BundleRolloutJob(j.f.groupStore, j.roll)
        val job = j.create(JobKinds.BUNDLE_ROLLOUT, mapOf(JobKinds.PROFILE_ID to single.profileId))
        val autoscaler = j.autoscaler(rollout)

        j.runToEnd(j.runner(rollout), job, between = autoscaler::runOnce).state shouldBe JobState.SUCCEEDED

        j.f.servers.get(old) shouldBe null
        j.f.servers
            .listByGroup(single.id)
            .map { it.value.state } shouldBe listOf(ServerState.RUNNING)
    }

    @Test
    fun `a bundle rollout replaces the servers of that profile only`() {
        val proxy = group(GroupType.PROXY, id = "proxy")
        val lobby = group(id = "lobby")
        val j = JobsFixture(listOf(lobby, proxy))
        val oldProxy = j.running(proxy)
        val backend = j.running(lobby)
        val job = j.create(JobKinds.BUNDLE_ROLLOUT, mapOf(JobKinds.PROFILE_ID to "velocity-4.3.0"))

        j.runToEnd(j.runner(BundleRolloutJob(j.f.groupStore, j.roll)), job).state shouldBe JobState.SUCCEEDED

        j.f.servers.get(oldProxy) shouldBe null
        j.f.servers
            .get(backend)
            ?.value
            ?.state shouldBe ServerState.RUNNING
        j.f.servers
            .listByGroup(proxy.id)
            .map { it.value.state } shouldBe listOf(ServerState.RUNNING)
    }

    // Its one volume makes a STATIC server stop first, which must not take the lobbies on the same profile down with it.
    @Test
    fun `a rollout keeps a dynamic group running although a STATIC one shares its profile`() {
        val lobby = group(id = "lobby")
        val smp = group(GroupType.STATIC, id = "smp")
        val j = JobsFixture(listOf(lobby, smp))
        val old = listOf(j.running(lobby), j.running(smp))
        val job =
            j.create(
                JobKinds.BUNDLE_ROLLOUT,
                mapOf(JobKinds.PROFILE_ID to lobby.profileId, JobKinds.BATCH_SIZE to "2"),
            )
        val running = mutableListOf<Int>()

        val done =
            j.runToEnd(j.runner(BundleRolloutJob(j.f.groupStore, j.roll)), job, between = {
                running +=
                    j.f.servers
                        .listByGroup(lobby.id)
                        .count { it.value.state == ServerState.RUNNING }
            })

        done.state shouldBe JobState.SUCCEEDED
        running.min() shouldBe 1
        old.map(j.f.servers::get) shouldBe listOf(null, null)
    }

    @Test
    fun `a group whose replacements crash stops only its own part of a rollout (D-0300)`() {
        val arena = group(id = "arena")
        val lobby = group(id = "lobby")
        val smp = group(GroupType.STATIC, id = "smp")
        val j = JobsFixture(listOf(arena, lobby, smp))
        val arenas = List(2) { j.running(arena) }
        val others = listOf(j.running(lobby), j.running(lobby), j.running(smp))
        // The first batch mixes the broken group with a healthy one.
        val rollout = BundleRolloutJob(j.f.groupStore, j.roll)
        val job =
            j.create(
                JobKinds.BUNDLE_ROLLOUT,
                mapOf(JobKinds.PROFILE_ID to arena.profileId, JobKinds.BATCH_SIZE to "3"),
            )
        val crashing = {
            j.f.servers
                .listByGroup(arena.id)
                .map { it.value.id }
                .toSet()
        }

        val done = j.runToEnd(j.runner(rollout), job, failing = crashing)

        done.state shouldBe JobState.FAILED
        done.message shouldContain "arena"
        done.message shouldNotContain "lobby"
        arenas.map { j.f.state(it) } shouldBe List(2) { ServerState.RUNNING }
        others.map(j.f.servers::get) shouldBe listOf(null, null, null)
        listOf(lobby to 2, smp to 1).forEach { (group, size) ->
            j.f.servers
                .listByGroup(group.id)
                .map { it.value.state } shouldBe List(size) { ServerState.RUNNING }
        }
    }

    @Test
    fun `replacements that never start count as broken once their time is up`() {
        val arena = group(id = "arena")
        val lobby = group(id = "lobby")
        val j = JobsFixture(listOf(arena, lobby))
        val old = listOf(j.running(arena), j.running(lobby))
        val rollout = BundleRolloutJob(j.f.groupStore, j.roll)
        val job =
            j.create(
                JobKinds.BUNDLE_ROLLOUT,
                mapOf(JobKinds.PROFILE_ID to arena.profileId, JobKinds.BATCH_SIZE to "1"),
            )
        val runner = j.runner(rollout)
        val rolling = RollingGroups(j.jobs, listOf(rollout))
        repeat(4) { runner.runOnce() }
        rolling.current() shouldBe setOf(arena.id, lobby.id)

        j.f.clock.advance(j.f.properties.timeouts.untilRunning + JobsFixture.TICK)
        runner.runOnce()

        rolling.current() shouldBe setOf(lobby.id)
        val done = j.runToEnd(runner, job)
        done.state shouldBe JobState.FAILED
        done.message shouldContain "arena"
        j.f.state(old.first()) shouldBe ServerState.RUNNING
        j.f.servers.get(old.last()) shouldBe null
    }

    @Test
    fun `an unknown job kind fails`() {
        val j = JobsFixture(listOf(group(id = "lobby")))
        val job = j.create("unknown.kind")

        j.runToEnd(j.runner(), job).message shouldContain "Unknown job kind"
    }

    private fun provider(source: ForwardingTokenSource) =
        StaticListableBeanFactory(mapOf("source" to source)).getBeanProvider(ForwardingTokenSource::class.java)

    private class FakeTokenSource(
        private val tokens: MutableList<String>,
    ) : ForwardingTokenSource {
        override fun tokens(): List<String> = tokens.toList()

        override fun add(token: String) {
            tokens += token
        }

        override fun remove(token: String) {
            tokens -= token
        }
    }
}
