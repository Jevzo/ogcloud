package io.ogwars.cloud.node.core.query

import java.lang.System.Logger.Level.WARNING
import java.util.concurrent.CompletableFuture

/**
 * A list of the group's that this node keeps, such as its NPCs: loaded again on every Welcome and after every change of
 * it (D-0104). Each load asks after the previous one applied, so an older answer never lands last.
 */
class KeptList<T>(
    private val what: String,
    private val ask: () -> CompletableFuture<List<T>>,
    private val apply: (List<T>) -> Unit,
) {
    private var last: CompletableFuture<Unit> = CompletableFuture.completedFuture(Unit)
    private val log = System.getLogger(KeptList::class.java.name)

    @Synchronized
    fun reload(): CompletableFuture<Unit> {
        last = last.handle { _, _ -> }.thenCompose { ask() }.thenApply(apply)
        return last
    }

    /** Loads it again if that failed the last time, for a list that must not be missing for long. */
    @Synchronized
    fun retry() {
        if (last.isCompletedExceptionally) refresh()
    }

    /** A failure is logged, and the next change or Welcome loads it. */
    fun refresh() {
        reload().whenComplete { _, error -> if (error != null) log.log(WARNING, "Could not load $what", error) }
    }
}
