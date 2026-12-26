package io.ogwars.cloud.domain.common

/**
 * Tells the failures of a dependency that is away, which trying again later repairs, from those that stay. Each adapter
 * knows its own; [isOutage] is asked about an error and every cause of it.
 */
fun interface OutageDetector {
    fun isOutage(error: Throwable): Boolean
}

/** Whether [error] or anything that caused it is an outage of one of the dependencies. */
fun List<OutageDetector>.isOutage(error: Throwable): Boolean =
    generateSequence(error) { it.cause }.take(MAX_CAUSES).any { cause -> any { it.isOutage(cause) } }

/** Bounds a chain of causes that leads back to itself. */
private const val MAX_CAUSES = 20
