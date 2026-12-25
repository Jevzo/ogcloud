package io.ogwars.cloud.controller.leader

/**
 * Runs [action] for each item of a leader loop. One that fails goes to [onFailure] and the others still get their turn;
 * losing the Lease, which interrupts the loop, ends it.
 */
inline fun <T> Iterable<T>.forEachGuarded(
    onFailure: (T, Exception) -> Unit,
    action: (T) -> Unit,
) {
    for (item in this) {
        try {
            action(item)
        } catch (e: Exception) {
            if (e.isInterruption()) throw e
            onFailure(item, e)
        }
    }
}

fun Exception.isInterruption(): Boolean =
    Thread.currentThread().isInterrupted ||
        generateSequence<Throwable>(this) { it.cause }.any { it is InterruptedException }
