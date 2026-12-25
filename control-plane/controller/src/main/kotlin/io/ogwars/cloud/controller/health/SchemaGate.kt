package io.ogwars.cloud.controller.health

import io.ogwars.cloud.persistence.SchemaVersionProbe
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Duration

/** Holds work back until the API has migrated the schema: an upgrade rolls both at once (D-0009). */
fun interface SchemaGate {
    /** Runs [work] once the schema is migrated, unless the result was closed before; closing waits for [work] to return. */
    fun whenMigrated(work: () -> Unit): AutoCloseable
}

@Component
class PollingSchemaGate(
    private val probe: SchemaVersionProbe,
) : SchemaGate {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun whenMigrated(work: () -> Unit): AutoCloseable =
        Wait(work).also { Thread.ofVirtual().name("schema-wait").start(it) }

    private inner class Wait(
        private val work: () -> Unit,
    ) : Runnable,
        AutoCloseable {
        private val lock = Any()

        @Volatile
        private var closed = false

        override fun run() {
            while (!closed && !migrated()) Thread.sleep(POLL)
            synchronized(lock) { if (!closed) work() }
        }

        override fun close() = synchronized(lock) { closed = true }

        // An unreachable database is waited for like one that is not migrated yet.
        private fun migrated(): Boolean =
            try {
                probe.isReached(probe.appliedVersion()).also {
                    if (!it) log.info("Waiting for schema version {}", probe.requiredVersion)
                }
            } catch (e: RuntimeException) {
                if (!closed) log.warn("Cannot read the schema version yet", e)
                false
            }
    }

    private companion object {
        val POLL: Duration = Duration.ofSeconds(1)
    }
}
