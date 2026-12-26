package io.ogwars.cloud.node.core.runtime

import io.ogwars.cloud.contracts.SaveHold
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/**
 * Keeps the server from saving its worlds while the template agent beside it reads them (D-0323). The two talk through
 * files in the server's directory, [data]. [nanoTime] is the monotonic clock.
 */
internal class WorldHold(
    private val data: Path,
    private val platform: ServerPlatform,
    private val nanoTime: () -> Long,
) : AutoCloseable {
    private val log = System.getLogger(javaClass.name)
    private var hold: Hold? = null
    private var closed = false

    /** Looks for a request, answers it, and ends the hold once the request is gone or took too long. */
    fun check() {
        val request = request()
        val answer =
            synchronized(this) {
                if (closed) return
                if (hold?.id != request?.first()) release()
                if (request == null) return
                val current = hold ?: return begin(request.first(), SaveHold.WRITE_FIRST in request)
                advance(current)
            }
        // Not under the lock, which the server's own thread takes: a volume that hangs must not hang the game.
        if (answer != null) Files.writeString(data.resolve(SaveHold.ANSWER_FILE), answer)
    }

    /** Lets [world] save again before it is unloaded: 1.8 forgets what a world with its saving off had changed. */
    fun unloading(world: ServerWorld) = synchronized(this) { hold?.letGo(world) ?: Unit }

    /** Lets the server save again at once: it writes its worlds only after the plugin is gone. */
    override fun close() =
        synchronized(this) {
            closed = true
            release()
        }

    /** The request's words, its id first; null without one, or when nobody can read it. */
    private fun request(): List<String>? =
        try {
            Files
                .readString(data.resolve(SaveHold.REQUEST_FILE))
                .split(' ', '\n')
                .filter(String::isNotEmpty)
                .ifEmpty { null }
        } catch (_: IOException) {
            null
        }

    private fun begin(
        id: String,
        writeFirst: Boolean,
    ) {
        val begun = Hold(id, nanoTime()).also { hold = it }
        platform.onServerThread {
            // Not under the lock: writing the worlds can take seconds, and the request may end meanwhile.
            if (writeFirst) {
                runCatching(platform::writeWorlds).onFailure {
                    log.log(System.Logger.Level.WARNING, "The worlds could not be written before they are read", it)
                }
            }
            synchronized(this) {
                if (hold === begun && !begun.over) begun.stopSaving(platform.worlds(), nanoTime())
            }
        }
    }

    /** The answer, once it is due: what was on its way to the disk when saving stopped is there by then. */
    private fun advance(hold: Hold): String? {
        val stopped = hold.stopped
        if (!hold.over && nanoTime() - hold.begun >= LIMIT) {
            log.log(System.Logger.Level.WARNING, "The files are still being read; the server saves again")
            hold.end()
        }
        if (hold.over || hold.answered || stopped == null || nanoTime() - stopped < SETTLE) return null
        hold.answered = true
        return hold.id
    }

    private fun release() {
        hold?.end()
        hold = null
    }

    private class Hold(
        val id: String,
        val begun: Long,
    ) {
        /** When the worlds stopped saving, and those that had saved by themselves until then. */
        var stopped: Long? = null
        private var worlds = emptyList<ServerWorld>()
        var answered = false
        var over = false

        fun stopSaving(
            all: List<ServerWorld>,
            now: Long,
        ) {
            worlds = all.filter(ServerWorld::autoSave)
            worlds.forEach { it.autoSave = false }
            stopped = now
        }

        fun letGo(world: ServerWorld) {
            if (world !in worlds) return
            world.autoSave = true
            worlds = worlds - world
        }

        fun end() {
            worlds.forEach { it.autoSave = true }
            worlds = emptyList()
            over = true
        }
    }

    private companion object {
        val SETTLE = Duration.ofSeconds(SaveHold.SETTLE_SECONDS.toLong()).toNanos()
        val LIMIT = Duration.ofSeconds(SaveHold.LIMIT_SECONDS.toLong()).toNanos()
    }
}
