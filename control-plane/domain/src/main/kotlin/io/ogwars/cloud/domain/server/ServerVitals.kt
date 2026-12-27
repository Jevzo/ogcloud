package io.ogwars.cloud.domain.server

/** How a server is doing, as its last heartbeat told: its tick rate, which proxies have none of, and Java's heap. */
data class ServerVitals(
    val ticksPerSecond: Double?,
    val millisPerTick: Double?,
    val memoryUsedBytes: Long,
    val memoryMaxBytes: Long,
) {
    /** Whether a server can report this; its plugins could send anything. */
    val isPlausible: Boolean
        get() =
            listOfNotNull(ticksPerSecond, millisPerTick).all { it.isFinite() && it >= 0 } &&
                memoryUsedBytes >= 0 &&
                memoryMaxBytes > 0
}
