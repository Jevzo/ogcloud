package io.ogwars.cloud.paper

import io.ogwars.cloud.bukkit.TickSource
import io.ogwars.cloud.node.core.runtime.TickWindow
import org.bukkit.plugin.Plugin
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Folia ticks every region on its own thread and fires its tick events per region, so a heartbeat reports the
 * slowest region holding players. Each player's numbers are read in their own region, through their scheduler,
 * since Folia answers `getTPS` and `getAverageTickTime` only for the region calling them (D-0135).
 */
internal class RegionTicks(
    private val samples: RegionSamples = RegionSamples(STALE_AFTER),
) : TickSource {
    @Volatile
    override var started = false
        private set

    override fun tps() = samples.tps()

    override fun mspt() = samples.mspt()

    override fun start(plugin: Plugin) {
        plugin.server.globalRegionScheduler.run(plugin) { started = true }
        plugin.server.globalRegionScheduler.runAtFixedRate(plugin, { refresh(plugin) }, PERIOD_TICKS, PERIOD_TICKS)
    }

    private fun refresh(plugin: Plugin) {
        val online = plugin.server.onlinePlayers
        samples.keep(online.mapTo(HashSet()) { it.uniqueId })
        online.forEach { player ->
            player.scheduler.run(
                plugin,
                { samples.record(player.uniqueId, plugin.server.tps.first(), plugin.server.averageTickTime) },
                null,
            )
        }
    }

    private companion object {
        // A heartbeat goes out every 5 seconds (node-core); the refresh follows it, 100 ticks at full speed.
        const val PERIOD_TICKS = 100L

        // Two refreshes without an answer: the region has not ticked our task for that long.
        val STALE_AFTER: Duration = Duration.ofSeconds(10)
    }
}

/**
 * The latest numbers of each player's region. A region that stops answering counts as falling behind from then on,
 * as a hung main thread does on Paper; without players the server reports an idle full tick rate. [nanoTime] is the
 * monotonic clock.
 */
internal class RegionSamples(
    staleAfter: Duration,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    private class Sample(
        val tps: Double,
        val mspt: Double,
        val at: Long,
    )

    private val staleAfterNanos = staleAfter.toNanos()
    private val samples = ConcurrentHashMap<UUID, Sample>()

    fun record(
        player: UUID,
        tps: Double,
        mspt: Double,
    ) {
        samples[player] = Sample(tps, mspt, nanoTime())
    }

    /** Drops the players who left. */
    fun keep(online: Set<UUID>) {
        samples.keys.retainAll(online)
    }

    fun tps(): Double {
        val now = nanoTime()
        val slowest = samples.values.minOfOrNull { sample -> sample.tps * staleFactor(now - sample.at) }
        return minOf(TickWindow.MAX_TPS, slowest ?: TickWindow.MAX_TPS)
    }

    fun mspt(): Double {
        val now = nanoTime()
        return samples.values.maxOfOrNull { maxOf(it.mspt, overrunMillis(now - it.at)) } ?: 0.0
    }

    /** 1 while answers come in time; then falls with the time since the last answer. */
    private fun staleFactor(ageNanos: Long): Double {
        if (ageNanos <= staleAfterNanos) return 1.0
        return staleAfterNanos.toDouble() / ageNanos
    }

    private fun overrunMillis(ageNanos: Long) = (ageNanos - staleAfterNanos).coerceAtLeast(0) / NANOS_PER_MILLI

    private companion object {
        const val NANOS_PER_MILLI = 1_000_000.0
    }
}
