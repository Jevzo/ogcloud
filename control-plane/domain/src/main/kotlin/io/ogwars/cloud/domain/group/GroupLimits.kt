package io.ogwars.cloud.domain.group

import java.math.BigDecimal
import java.time.Duration

/** What a group may ask for when it is saved; one stored before a limit still loads (D-0301). */
object GroupLimits {
    /** The whole network is designed for 300 servers (D-0053, D-0327). */
    const val MAX_SERVERS = 1_000

    /** A day. */
    const val MAX_WAIT_SECONDS = 86_400L
    private val MAX_WAIT: Duration = Duration.ofSeconds(MAX_WAIT_SECONDS)

    /** As exact as thresholds are stored. */
    private const val THRESHOLD_DECIMALS = 3

    fun check(group: Group) {
        val scaling = group.scaling
        require(scaling.maxInstances <= MAX_SERVERS) { "A group has at most $MAX_SERVERS servers" }
        require(scaling.cooldown <= MAX_WAIT) { "cooldown must be at most ${MAX_WAIT.seconds} seconds" }
        require(group.drainTimeout <= MAX_WAIT) { "drainTimeout must be at most ${MAX_WAIT.seconds} seconds" }
        require(listOf(scaling.scaleUpThreshold, scaling.scaleDownThreshold).all(::isExact)) {
            "thresholds have at most $THRESHOLD_DECIMALS decimals"
        }
    }

    private fun isExact(threshold: Double) =
        BigDecimal.valueOf(threshold).stripTrailingZeros().scale() <= THRESHOLD_DECIMALS
}
