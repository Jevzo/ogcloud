package io.ogwars.cloud.domain.server

import java.time.Duration

/** How a server is doing, as its last heartbeat told: its tick rate, which proxies have none of, and Java's heap. */
data class ServerVitals(
    val ticksPerSecond: Double?,
    /** Null too while a server had nothing to measure, as Folia without players. */
    val millisPerTick: Double?,
    val memoryUsedBytes: Long,
    val memoryMaxBytes: Long,
) {
    /** Whether a server can report this; its plugins could send anything. */
    val isPlausible: Boolean
        get() =
            (ticksPerSecond == null || ticksPerSecond in 0.0..MOST_TICKS_PER_SECOND) &&
                (millisPerTick == null || millisPerTick in 0.0..MOST_MILLIS_PER_TICK) &&
                memoryMaxBytes in 1..MOST_MEMORY_BYTES &&
                memoryUsedBytes in 0..memoryMaxBytes

    companion object {
        /** Several heartbeats, which come every 5 seconds. */
        val VALID_FOR: Duration = Duration.ofSeconds(30)

        /** Minecraft's own rate; the plugins report no more. */
        private const val MOST_TICKS_PER_SECOND = 20.0
        private val MOST_MILLIS_PER_TICK = Duration.ofHours(1).toMillis().toDouble()

        /** 16 TiB, more than any machine's. */
        private const val MOST_MEMORY_BYTES = 1L shl 44
    }
}
