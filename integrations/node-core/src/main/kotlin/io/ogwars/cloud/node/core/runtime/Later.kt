package io.ogwars.cloud.node.core.runtime

import java.time.Duration
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Runs [task] once after [delay]; a failure is logged as that of [name], since nobody waits for what comes of it. */
fun ScheduledExecutorService.later(
    delay: Duration,
    name: String,
    log: System.Logger,
    task: () -> Unit,
) {
    val guarded =
        Runnable { runCatching(task).onFailure { log.log(System.Logger.Level.WARNING, "The $name failed", it) } }
    schedule(guarded, delay.toMillis(), TimeUnit.MILLISECONDS)
}
