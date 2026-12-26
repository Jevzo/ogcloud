package io.ogwars.cloud.node.core.sdk

import io.ogwars.cloud.contracts.LiveChannelLimits
import kotlin.math.min

/**
 * What this server may still publish, counted as the gateway counts it. Messages the gateway would drop anyway stay here:
 * on the way they would only hold up the server's heartbeats.
 */
internal class PublishBudget(
    private val nanoTime: () -> Long,
) {
    private var tokens = BURST
    private var refilled = nanoTime()
    private var dropped = 0L
    private var reported: Long? = null

    /** Spends one publish; false when there is none left. */
    @Synchronized
    fun take(): Boolean {
        val now = nanoTime()
        tokens = min(BURST, tokens + (now - refilled) * BURST / NANOS_PER_SECOND)
        refilled = now
        if (tokens >= 1) {
            tokens--
            return true
        }
        dropped++
        return false
    }

    /** How many publishes were refused since the last report, or null within a minute of it. */
    @Synchronized
    fun report(): Long? {
        val now = nanoTime()
        if (reported?.let { now - it < REPORT_NANOS } == true) return null
        reported = now
        return dropped.also { dropped = 0 }
    }

    private companion object {
        const val BURST = LiveChannelLimits.PUBLISHES_PER_SECOND.toDouble()
        const val NANOS_PER_SECOND = 1e9
        const val REPORT_NANOS = 60_000_000_000L
    }
}
