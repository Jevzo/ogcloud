package io.ogwars.cloud.vanilla

import java.time.Duration
import java.time.Instant
import java.time.InstantSource
import java.util.concurrent.ConcurrentHashMap

/**
 * Runs OgCloud's part of a hook inside Minecraft's own loops, where a failure would end the server tick or a player's
 * login. As Bukkit does with a plugin's listener, whatever it throws is logged, for a hook that fails on every tick
 * once a minute, and the server goes on.
 */
class HookGuard(
    private val clock: InstantSource,
    private val warn: (String, Throwable) -> Unit,
) {
    private val warned = ConcurrentHashMap<String, Instant>()

    fun run(
        what: String,
        hook: () -> Unit,
    ) = ask(what, Unit, hook)

    fun <T> ask(
        what: String,
        fallback: T,
        hook: () -> T,
    ): T =
        try {
            hook()
        } catch (e: Throwable) {
            // Also an error, such as another mod's clash with a method OgCloud calls.
            if (due(what)) warn("OgCloud could not handle $what", e)
            fallback
        }

    private fun due(what: String): Boolean {
        val now = clock.instant()
        var due = false
        warned.compute(what) { _, last ->
            due = last == null || Duration.between(last, now) >= WARN_EVERY
            if (due) now else last
        }
        return due
    }

    private companion object {
        val WARN_EVERY: Duration = Duration.ofMinutes(1)
    }
}
