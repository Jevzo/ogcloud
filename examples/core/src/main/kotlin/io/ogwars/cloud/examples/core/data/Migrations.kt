package io.ogwars.cloud.examples.core.data

import java.sql.Connection

/**
 * A plugin's tables: the files `/migrations/<part>/1.sql`, `2.sql` and so on in its jar, each run once for the whole
 * network, whichever server or proxy starts first.
 */
class Migrations(
    private val part: String,
    private val jar: Class<*>,
) {
    /** In one transaction, so a file that fails leaves nothing behind. */
    fun run(connection: Connection) {
        // The others wait here, and find the work done.
        connection.query("SELECT pg_advisory_xact_lock(?)", LOCK) {}
        connection.update("CREATE TABLE IF NOT EXISTS migrations (part text PRIMARY KEY, version int NOT NULL)")
        val done =
            connection.query("SELECT version FROM migrations WHERE part = ?", part) { getInt(1) }.firstOrNull() ?: 0
        val latest =
            generateSequence(done + 1) { it + 1 }
                .map { it to file(it) }
                .takeWhile { (_, sql) -> sql != null }
                .onEach { (_, sql) -> connection.createStatement().use { it.execute(sql) } }
                .lastOrNull()
                ?.first ?: return
        connection.update(
            "INSERT INTO migrations VALUES (?, ?) ON CONFLICT (part) DO UPDATE SET version = excluded.version",
            part,
            latest,
        )
    }

    private fun file(version: Int): String? =
        jar.getResourceAsStream("/migrations/$part/$version.sql")?.use { it.readBytes().decodeToString() }

    private companion object {
        /** Any number will do, as long as nobody else locks the same one in this database. */
        const val LOCK = 7_061_724_250_719L
    }
}
