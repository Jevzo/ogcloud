package io.ogwars.cloud.bukkit

import com.destroystokyo.paper.event.server.ServerTickEndEvent
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.plugin.Plugin

/** A server's tick rate and time per tick, for heartbeats. */
interface TickSource {
    fun tps(): Double

    fun mspt(): Double

    /** Starts measuring for [plugin]; the server stops whatever it registered when the plugin is disabled. */
    fun start(plugin: Plugin)

    companion object {
        /** Minecraft's tick rate; no server reports more. */
        const val MAX_TPS = 20.0
    }
}

/**
 * Ticks per second and milliseconds per tick over the last [WINDOW] ticks. Paper and PandaSpigot fire
 * [ServerTickEndEvent] for their one main thread, so one measure serves both. [nanoTime] is the monotonic clock.
 */
class TickSampler(
    private val nanoTime: () -> Long = System::nanoTime,
) : Listener,
    TickSource {
    override fun start(plugin: Plugin) = plugin.server.pluginManager.registerEvents(this, plugin)

    private val ends = LongArray(WINDOW)
    private val durations = DoubleArray(WINDOW)
    private var count = 0
    private var next = 0

    @EventHandler(priority = EventPriority.MONITOR)
    fun onTickEnd(event: ServerTickEndEvent) = record(event.tickDuration)

    @Synchronized
    fun record(durationMillis: Double) {
        ends[next] = nanoTime()
        durations[next] = durationMillis
        next = (next + 1) % WINDOW
        if (count < WINDOW) count++
    }

    /** Measured up to now, not the last tick, so a hung main thread shows as falling TPS in the heartbeats. */
    @Synchronized
    override fun tps(): Double {
        if (count < 2) return TickSource.MAX_TPS
        val oldest = ends[if (count < WINDOW) 0 else next]
        val seconds = (nanoTime() - oldest) / NANOS_PER_SECOND
        return if (seconds <= 0) TickSource.MAX_TPS else minOf(TickSource.MAX_TPS, (count - 1) / seconds)
    }

    @Synchronized
    override fun mspt(): Double = if (count == 0) 0.0 else durations.take(count).average()

    private companion object {
        const val WINDOW = 100
        const val NANOS_PER_SECOND = 1_000_000_000.0
    }
}
