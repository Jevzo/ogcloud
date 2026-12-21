package io.ogwars.cloud.paper

import io.ogwars.cloud.bukkit.TickSource
import org.bukkit.plugin.Plugin
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Folia ticks every region on its own thread and fires its tick events per region, so a heartbeat reports the
 * slowest region holding players. Each player's numbers are read in their own region, through their scheduler,
 * since Folia answers `getTPS` and `getAverageTickTime` only for the region calling them (D-0135).
 */
internal class RegionTicks(
    private val samples: RegionSamples = RegionSamples(),
) : TickSource {
    override fun tps() = samples.tps()

    override fun mspt() = samples.mspt()

    override fun start(plugin: Plugin) {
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
        // A heartbeat goes out every 5 seconds (node-core).
        const val PERIOD_TICKS = 100L
    }
}

/** The latest numbers of each player's region; without players the server reports an idle full tick rate. */
internal class RegionSamples {
    private class Sample(
        val tps: Double,
        val mspt: Double,
    )

    private val samples = ConcurrentHashMap<UUID, Sample>()

    fun record(
        player: UUID,
        tps: Double,
        mspt: Double,
    ) {
        samples[player] = Sample(tps, mspt)
    }

    /** Drops the players who left. */
    fun keep(online: Set<UUID>) {
        samples.keys.retainAll(online)
    }

    fun tps(): Double = minOf(MAX_TPS, samples.values.minOfOrNull { it.tps } ?: MAX_TPS)

    fun mspt(): Double = samples.values.maxOfOrNull { it.mspt } ?: 0.0

    private companion object {
        const val MAX_TPS = 20.0
    }
}
