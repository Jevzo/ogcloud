package io.ogwars.cloud.controller

import io.ogwars.cloud.controller.config.ControllerProperties
import io.ogwars.cloud.controller.config.LeaderElectionProperties
import io.ogwars.cloud.controller.health.OPEN_SCHEMA_GATE
import io.ogwars.cloud.controller.health.SchemaGate
import io.ogwars.cloud.controller.leader.LeaderGate
import io.ogwars.cloud.controller.leader.LeaderLoop
import io.ogwars.cloud.controller.leader.LeaderService
import io.fabric8.kubernetes.client.KubernetesClient
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

class LeaderGateTest {
    private val gates = mutableListOf<Replica>()

    @AfterEach
    fun stop() {
        gates.forEach { it.close() }
    }

    @Test
    fun `exactly one replica leads and runs the loops`() {
        val (a, b) = replicas("one-leader")

        runBlocking { eventually(ELECTION_TIMEOUT) { listOf(a, b).count { it.gate.isLeader } shouldBe 1 } }
        val (leader, standby) = if (a.gate.isLeader) a to b else b to a
        runBlocking { eventually(ELECTION_TIMEOUT) { leader.loop.runs.get() shouldBeGreaterThan 0 } }

        standby.loop.runs.get() shouldBe 0
    }

    @Test
    fun `nobody campaigns before the schema is migrated`() {
        var campaign: (() -> Unit)? = null
        val schema =
            SchemaGate {
                campaign = it
                AutoCloseable {}
            }
        val replica = Replica("old-schema", "a", schema = schema).also { gates += it }

        replica.gate.start()
        replica.gate.isLeader shouldBe false
        campaign.shouldNotBeNull().invoke()

        runBlocking { eventually(ELECTION_TIMEOUT) { replica.gate.isLeader shouldBe true } }
    }

    @Test
    fun `a standby takes over when the leader stops`() {
        val (a, b) = replicas("takeover")
        runBlocking { eventually(ELECTION_TIMEOUT) { listOf(a, b).count { it.gate.isLeader } shouldBe 1 } }
        val (leader, standby) = if (a.gate.isLeader) a to b else b to a

        leader.gate.stop()

        runBlocking { eventually(ELECTION_TIMEOUT) { standby.gate.isLeader shouldBe true } }
        runBlocking { eventually(ELECTION_TIMEOUT) { standby.loop.runs.get() shouldBeGreaterThan 0 } }
        leader.gate.isLeader shouldBe false
        val stoppedAt = leader.loop.runs.get()
        runBlocking { eventually(ELECTION_TIMEOUT) { standby.loop.runs.get() shouldBeGreaterThan stoppedAt + 2 } }
        leader.loop.runs.get() shouldBe stoppedAt
    }

    @Test
    fun `a failing loop is counted and keeps running`() {
        val replica = Replica("failing", "solo", CountingLoop(failing = true)).also(gates::add)
        replica.gate.start()

        runBlocking { eventually(ELECTION_TIMEOUT) { replica.loop.runs.get() shouldBeGreaterThan 2 } }

        replica.meters
            .find(
                "ogcloud.controller.loop.failures",
            ).counters()
            .map { it.id.getTag("loop") } shouldContainExactly
            listOf(CountingLoop.NAME)
    }

    @Test
    fun `runNow runs a loop at once on the leader and nowhere else`() {
        val (a, b) = replicas("run-now") { CountingLoop(interval = Duration.ofHours(1)) }
        runBlocking { eventually(ELECTION_TIMEOUT) { listOf(a, b).count { it.loop.runs.get() == 1 } shouldBe 1 } }
        val (leader, standby) = if (a.gate.isLeader) a to b else b to a

        leader.gate.runNow(CountingLoop.NAME)
        standby.gate.runNow(CountingLoop.NAME)

        runBlocking { eventually(ELECTION_TIMEOUT) { leader.loop.runs.get() shouldBe 2 } }
        standby.loop.runs.get() shouldBe 0
    }

    @Test
    fun `a leader whose services fail to start retries them and only then runs its loops`() {
        var attempts = 0
        val flaky =
            object : LeaderService {
                override fun startLeading() {
                    attempts++
                    check(attempts > 1) { "informer list failed" }
                }

                override fun stopLeading() = Unit
            }
        val replica = Replica("flaky-services", "solo", services = listOf(flaky)).also(gates::add)

        replica.gate.start()

        runBlocking { eventually(ELECTION_TIMEOUT) { replica.loop.runs.get() shouldBeGreaterThan 0 } }
        attempts shouldBe 2
        replica.meters
            .find("ogcloud.controller.leader.service.failures")
            .counter()
            ?.count() shouldBe 1.0
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `a leader that cannot reach the API server stops before another one leads`(hangs: Boolean) {
        val api = LeaseApi()
        val fronts = listOf(api.front(), api.front())
        val (cut, other) =
            fronts.mapIndexed { i, front -> Replica("cut", "$i", client = front.client()).also(gates::add) }
        cut.gate.start()
        runBlocking { eventually(ELECTION_TIMEOUT) { cut.gate.isLeader shouldBe true } }
        other.gate.start()

        if (hangs) fronts[0].hang() else fronts[0].refuse()

        runBlocking { eventually(ELECTION_TIMEOUT) { cut.gate.isLeader shouldBe false } }
        other.gate.isLeader shouldBe false
        val stoppedAt = cut.loop.runs.get()
        runBlocking { eventually(ELECTION_TIMEOUT) { other.gate.isLeader shouldBe true } }
        cut.loop.runs.get() shouldBe stoppedAt

        fronts[0].answer()
        other.gate.stop()
        runBlocking { eventually(ELECTION_TIMEOUT) { cut.loop.runs.get() shouldBeGreaterThan stoppedAt } }
        fronts.forEach(ApiFront::close)
    }

    @Test
    fun `a leader whose Lease another replica took stops, and leads again once that one is gone`() {
        val api = LeaseApi()
        val front = api.front()
        val replica = Replica("taken", "first", client = front.client()).also(gates::add)
        replica.gate.start()
        runBlocking { eventually(ELECTION_TIMEOUT) { replica.loop.runs.get() shouldBeGreaterThan 0 } }

        api.giveTo("second")

        runBlocking { eventually(ELECTION_TIMEOUT) { replica.gate.isLeader shouldBe false } }
        val stoppedAt = replica.loop.runs.get()
        // The second one never renews it.
        runBlocking { eventually(ELECTION_TIMEOUT) { replica.loop.runs.get() shouldBeGreaterThan stoppedAt } }
        replica.gate.isLeader shouldBe true
        front.close()
    }

    @Test
    fun `a service that is still starting when the leadership ends does not stay on`() {
        val starting = CountDownLatch(1)
        val on = AtomicInteger()
        val slow =
            object : LeaderService {
                override fun startLeading() {
                    starting.countDown()
                    // Deaf to interruption, as a service in the middle of a request may be.
                    val until = System.nanoTime() + SLOW_START.toNanos()
                    while (System.nanoTime() < until) Thread.onSpinWait()
                    on.incrementAndGet()
                }

                override fun stopLeading() = on.set(0)
            }
        val replica = Replica("slow-service", "solo", services = listOf(slow)).also(gates::add)
        replica.gate.start()
        starting.await(ELECTION_TIMEOUT.inWholeSeconds, TimeUnit.SECONDS) shouldBe true

        replica.gate.stop()

        on.get() shouldBe 0
        replica.loop.runs.get() shouldBe 0
    }

    private fun replicas(
        lease: String,
        loop: () -> CountingLoop = { CountingLoop() },
    ): Pair<Replica, Replica> {
        val a = Replica(lease, "a", loop()).also(gates::add)
        val b = Replica(lease, "b", loop()).also(gates::add)
        a.gate.start()
        b.gate.start()
        return a to b
    }

    private class CountingLoop(
        private val failing: Boolean = false,
        override val interval: Duration = Duration.ofMillis(100),
    ) : LeaderLoop {
        val runs = AtomicInteger()
        override val name = NAME

        override fun runOnce() {
            runs.incrementAndGet()
            if (failing) error("simulated loop failure")
        }

        companion object {
            const val NAME = "counting"
        }
    }

    private class Replica(
        lease: String,
        identity: String,
        val loop: CountingLoop = CountingLoop(),
        services: List<LeaderService> = emptyList(),
        private val client: KubernetesClient = TestCluster.client(),
        schema: SchemaGate = OPEN_SCHEMA_GATE,
    ) : AutoCloseable {
        val meters = SimpleMeterRegistry()
        val gate =
            LeaderGate(
                client,
                ControllerProperties(NAMESPACE, identity, FAST_ELECTION.copy(leaseName = lease)),
                listOf(loop),
                services,
                meters,
                schema,
            )

        override fun close() {
            gate.stop()
            client.close()
        }
    }

    private companion object {
        const val NAMESPACE = "leader-test"

        // Short timings keep the takeover test fast; production uses the defaults.
        val FAST_ELECTION =
            LeaderElectionProperties(
                leaseDuration = Duration.ofSeconds(3),
                renewDeadline = Duration.ofSeconds(2),
                retryPeriod = Duration.ofMillis(500),
                serviceRetry = Duration.ofMillis(200),
            )
        val ELECTION_TIMEOUT = 20.seconds
        val SLOW_START: Duration = Duration.ofMillis(300)

        init {
            TestCluster.createNamespace(NAMESPACE)
        }
    }
}
