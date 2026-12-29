package io.ogwars.cloud.node.core.moderation

import kotlin.math.min

/** Up to [most] at once, and [perSecond] more as time goes by. Not safe on several threads. */
internal class Allowance(
    private val most: Int,
    private val perSecond: Int,
    private val nanoTime: () -> Long,
) {
    private var left = most.toDouble()
    private var asked = nanoTime()

    /** Whether [amount] was still left, which it no longer is. */
    fun take(amount: Int): Boolean {
        val now = nanoTime()
        left = min(most.toDouble(), left + (now - asked) / NANOS_PER_SECOND * perSecond)
        asked = now
        return (amount <= left).also { if (it) left -= amount }
    }

    private companion object {
        const val NANOS_PER_SECOND = 1e9
    }
}
