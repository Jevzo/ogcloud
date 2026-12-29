package io.ogwars.cloud.node.core.runtime

/** How fast a server ticks. */
interface Ticks {
    /** Whether the server has ticked: until then it loads its worlds and lets nobody in. */
    val started: Boolean

    fun tps(): Double

    fun mspt(): Double

    fun sample() = HeartbeatSample.now(tps(), mspt())
}

/**
 * Ticks per second and milliseconds per tick over the last [WINDOW] ticks of a server's main thread, for heartbeats.
 * Measured up to now, not to the last tick, so a hung main thread shows as falling TPS. [nanoTime] is the monotonic
 * clock.
 */
class TickWindow(
    private val nanoTime: () -> Long = System::nanoTime,
) : Ticks {
    private val ends = LongArray(WINDOW)
    private val durations = DoubleArray(WINDOW)
    private var count = 0
    private var next = 0

    @get:Synchronized
    override val started: Boolean get() = count > 0

    @Synchronized
    fun record(durationMillis: Double) {
        ends[next] = nanoTime()
        durations[next] = durationMillis
        next = (next + 1) % WINDOW
        if (count < WINDOW) count++
    }

    @Synchronized
    override fun tps(): Double {
        if (count < 2) return MAX_TPS
        val oldest = ends[if (count < WINDOW) 0 else next]
        val seconds = (nanoTime() - oldest) / NANOS_PER_SECOND
        return if (seconds <= 0) MAX_TPS else minOf(MAX_TPS, (count - 1) / seconds)
    }

    @Synchronized
    override fun mspt(): Double = if (count == 0) 0.0 else durations.take(count).average()

    companion object {
        /** Minecraft's tick rate; no server reports more. */
        const val MAX_TPS = 20.0
        private const val WINDOW = 100
        private const val NANOS_PER_SECOND = 1_000_000_000.0
    }
}
