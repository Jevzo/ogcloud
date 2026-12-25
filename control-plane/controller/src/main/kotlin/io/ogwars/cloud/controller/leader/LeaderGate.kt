package io.ogwars.cloud.controller.leader

import io.ogwars.cloud.controller.config.ControllerProperties
import io.ogwars.cloud.controller.health.SchemaGate
import io.fabric8.kubernetes.client.ConfigBuilder
import io.fabric8.kubernetes.client.KubernetesClient
import io.fabric8.kubernetes.client.KubernetesClientBuilder
import io.fabric8.kubernetes.client.extended.leaderelection.LeaderCallbacks
import io.fabric8.kubernetes.client.extended.leaderelection.LeaderElectionConfigBuilder
import io.fabric8.kubernetes.client.extended.leaderelection.resourcelock.LeaderElectionRecord
import io.fabric8.kubernetes.client.extended.leaderelection.resourcelock.LeaseLock
import io.fabric8.kubernetes.client.extended.leaderelection.resourcelock.Lock
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.context.SmartLifecycle
import org.springframework.stereotype.Component
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Campaigns for the controller Lease and runs the [LeaderLoop]s and [LeaderService]s only while this replica leads. A replica that
 * loses the Lease stops its loops and campaigns again; stale writes are fenced by versions (D-0069). It first campaigns
 * once the schema is migrated.
 */
@Component
class LeaderGate(
    client: KubernetesClient,
    private val properties: ControllerProperties,
    private val loops: List<LeaderLoop>,
    private val services: List<LeaderService>,
    private val meters: MeterRegistry,
    private val schema: SchemaGate,
) : SmartLifecycle {
    private val log = LoggerFactory.getLogger(javaClass)
    private val running = AtomicBoolean(false)
    private val leading = AtomicBoolean(false)
    private val lock = Any()
    private val stopping = Any()
    private var waiting: AutoCloseable? = null
    private var election: CompletableFuture<*>? = null
    private var scheduler: ScheduledExecutorService? = null

    /** When the last successful renewal began, on the monotonic clock; the Lease holds from then. */
    @Volatile
    private var renewedAt = System.nanoTime()

    /**
     * The elector looks at its deadline between requests only. The shared client answers a dead API server with minutes
     * of retries, so the election has a client of its own that gives up early.
     */
    private val electionClient: KubernetesClient =
        KubernetesClientBuilder()
            .withConfig(
                ConfigBuilder(client.configuration)
                    .withRequestRetryBackoffLimit(0)
                    .withRequestTimeout(
                        properties.leaderElection.requestTimeout
                            .toMillis()
                            .toInt(),
                    ).withConnectionTimeout(
                        properties.leaderElection.requestTimeout
                            .toMillis()
                            .toInt(),
                    ).build(),
            ).build()

    init {
        Gauge.builder(LEADER_METRIC, leading) { if (it.get()) 1.0 else 0.0 }.register(meters)
    }

    val isLeader: Boolean get() = leading.get()

    override fun start() {
        running.set(true)
        waiting = schema.whenMigrated(::campaign)
    }

    override fun stop() {
        running.set(false)
        waiting?.close()
        // The loops end first, since cancelling releases the Lease and a standby then takes over at once.
        stopLeading()
        // Outside of the lock: the elector calls back into the gate while it holds a lock of its own.
        synchronized(lock) { election }?.cancel(true)
        electionClient.close()
    }

    override fun isRunning(): Boolean = running.get()

    private fun campaign() {
        val election = properties.leaderElection
        val config =
            LeaderElectionConfigBuilder()
                .withName(election.leaseName)
                .withLock(TimedLock(LeaseLock(properties.namespace, election.leaseName, properties.identity)))
                .withLeaseDuration(election.leaseDuration)
                .withRenewDeadline(election.renewDeadline)
                .withRetryPeriod(election.retryPeriod)
                .withReleaseOnCancel(true)
                .withLeaderCallbacks(
                    LeaderCallbacks(::startLeading, ::onLeadershipLost) { log.info("Controller leader is {}", it) },
                ).build()
        synchronized(lock) {
            if (!running.get()) return
            this.election =
                electionClient
                    .leaderElector()
                    .withConfig(config)
                    .build()
                    .start()
        }
    }

    private fun startLeading() {
        synchronized(lock) {
            if (!running.get()) return
            log.info("{} leads; starting {} services and {} loops", properties.identity, services.size, loops.size)
            val executor =
                Executors.newScheduledThreadPool(
                    maxOf(loops.size, 1),
                    Thread.ofVirtual().name("leader-loop-", 0).factory(),
                )
            scheduler = executor
            leading.set(true)
            executor.execute { startServicesThenLoops(executor) }
            val won = election
            Thread.ofVirtual().name("lease-watch").start { watchLease(executor, won) }
        }
    }

    /**
     * Ends the leadership of [executor] once the Lease was not renewed for the renew deadline. The elector does so too,
     * but asks the API server first to take the Lease back, and another replica may lead by the time that fails.
     */
    private fun watchLease(
        executor: ScheduledExecutorService,
        election: CompletableFuture<*>?,
    ) {
        val deadline = properties.leaderElection.renewDeadline
        while (!executor.isShutdown) {
            val left = deadline.minusNanos(System.nanoTime() - renewedAt)
            if (left.isPositive) {
                Thread.sleep(left)
                continue
            }
            log.warn(
                "{} could not renew the controller Lease within {}; stopping its loops",
                properties.identity,
                deadline,
            )
            stopLeading()
            // Ends the elector's own attempts; without this, a renewal that works after all would lead without loops.
            election?.cancel(true)
        }
    }

    /**
     * Services (the informers) start before the loops, so no loop acts while Kubernetes is not yet watched. A failed
     * start is retried for as long as this replica leads, instead of leading without them.
     */
    private fun startServicesThenLoops(executor: ScheduledExecutorService) {
        val started = mutableListOf<LeaderService>()
        try {
            services.forEach {
                it.startLeading()
                started += it
            }
        } catch (e: Exception) {
            started.asReversed().forEach(::stopQuietly)
            if (e.isInterruption() || executor.isShutdown) return
            log.error("Starting the leader services failed; retrying in {}", properties.leaderElection.serviceRetry, e)
            Counter.builder(SERVICE_FAILURES_METRIC).register(meters).increment()
            executor.schedule({
                startServicesThenLoops(executor)
            }, properties.leaderElection.serviceRetry.toMillis(), TimeUnit.MILLISECONDS)
            return
        }
        synchronized(lock) {
            if (scheduler !== executor) return
            loops.forEach { loop ->
                executor.scheduleWithFixedDelay(
                    { runGuarded(loop) },
                    0,
                    loop.interval.toMillis(),
                    TimeUnit.MILLISECONDS,
                )
            }
        }
    }

    private fun stopQuietly(service: LeaderService) {
        try {
            service.stopLeading()
        } catch (e: Exception) {
            log.error("Stopping leader service {} failed", service.javaClass.simpleName, e)
        }
    }

    /** Runs the loop named [name] now when this replica leads, e.g. when a job arrives; otherwise its next tick does. */
    fun runNow(name: String) {
        val loop = requireNotNull(loops.find { it.name == name }) { "No leader loop named $name" }
        synchronized(lock) { if (leading.get()) scheduler?.execute { runGuarded(loop) } }
    }

    private fun onLeadershipLost() {
        stopLeading()
        if (running.get()) {
            log.warn("{} lost the controller Lease; campaigning again", properties.identity)
            campaign()
        }
    }

    // One at a time, so nobody campaigns again while the loops and services of the last leadership still end.
    private fun stopLeading() {
        synchronized(stopping) {
            val executor =
                synchronized(lock) {
                    leading.set(false)
                    scheduler.also { scheduler = null }
                } ?: return
            executor.shutdownNow()
            if (!executor.awaitTermination(LOOP_STOP_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                log.error("Leader loops did not stop within {} s", LOOP_STOP_TIMEOUT_SECONDS)
            }
            // After the loops: one that was still starting the services has ended by then, so none is left running.
            services.forEach(::stopQuietly)
        }
    }

    // A loop that throws would never be scheduled again, so failures are logged, counted and retried next interval.
    private fun runGuarded(loop: LeaderLoop) {
        try {
            // runNow may overlap a scheduled run; one loop never runs twice at once.
            synchronized(loop) { loop.runOnce() }
        } catch (e: Exception) {
            // Losing the Lease interrupts running loops; that is not a failure of the loop.
            if (e.isInterruption()) {
                log.debug("Leader loop {} stopped with the leadership", loop.name, e)
                return
            }
            log.error("Leader loop {} failed; retrying in {}", loop.name, loop.interval, e)
            Counter
                .builder(LOOP_FAILURES_METRIC)
                .tag("loop", loop.name)
                .register(meters)
                .increment()
        }
    }

    /** Notes when the Lease was last renewed. */
    private inner class TimedLock(
        private val lease: Lock,
    ) : Lock by lease {
        private var began = System.nanoTime()

        // The elector dates a renewal before it reads the Lease, not when it writes it.
        override fun get(client: KubernetesClient): LeaderElectionRecord? {
            began = System.nanoTime()
            return lease.get(client)
        }

        override fun create(
            client: KubernetesClient,
            leaderElectionRecord: LeaderElectionRecord,
        ) {
            lease.create(client, leaderElectionRecord)
            renewedAt = began
        }

        override fun update(
            client: KubernetesClient,
            leaderElectionRecord: LeaderElectionRecord,
        ) {
            lease.update(client, leaderElectionRecord)
            renewedAt = began
        }
    }

    private companion object {
        const val LEADER_METRIC = "ogcloud.controller.leader"
        const val LOOP_FAILURES_METRIC = "ogcloud.controller.loop.failures"
        const val SERVICE_FAILURES_METRIC = "ogcloud.controller.leader.service.failures"
        const val LOOP_STOP_TIMEOUT_SECONDS = 10L
    }
}
