package io.ogwars.cloud.examples.core.data

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import org.postgresql.ds.PGSimpleDataSource
import java.nio.file.Path
import java.sql.Connection
import java.sql.SQLException
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource

/** Work on the database, always on threads of its own, since a server or proxy that waits for it stands still. */
class Database(
    val source: DataSource,
    private val executor: Executor,
) {
    /** Runs [work] in a transaction, which a failure undoes as a whole. */
    fun <T> run(work: (Connection) -> T): CompletableFuture<T> =
        CompletableFuture.supplyAsync({ transaction(work) }, executor)

    fun migrate(migrations: Migrations) = transaction(migrations::run)

    private fun <T> transaction(work: (Connection) -> T): T =
        source.connection.use { connection ->
            connection.autoCommit = false
            try {
                work(connection).also { connection.commit() }
            } catch (e: Throwable) {
                try {
                    connection.rollback()
                } catch (again: Exception) {
                    e.addSuppressed(again)
                }
                throw e
            }
        }
}

/** The connections of one server or proxy to PostgreSQL, from the plugin's `database.properties`. */
class Connections private constructor(
    private val pool: HikariDataSource,
) : AutoCloseable {
    private val threads = Executors.newVirtualThreadPerTaskExecutor()

    val database = Database(pool, threads)

    /** Makes the tables of [parts], now or as soon as the database answers. Until then whatever asks for it fails. */
    fun prepare(vararg parts: Migrations) {
        threads.execute {
            while (!pool.isClosed) {
                try {
                    parts.forEach(database::migrate)
                    return@execute
                } catch (e: SQLException) {
                    log.log(System.Logger.Level.WARNING, "The database does not answer yet, or refuses: ${e.message}")
                    Thread.sleep(AGAIN)
                }
            }
        }
    }

    /** Lets what is under way finish, such as the coins of a round that just ended. */
    override fun close() {
        threads.shutdown()
        if (!threads.awaitTermination(PATIENCE.toMillis(), TimeUnit.MILLISECONDS)) threads.shutdownNow()
        pool.close()
    }

    companion object {
        /** So that nobody waits long for an answer while the database is away. */
        private val PATIENCE: Duration = Duration.ofSeconds(3)
        private val IDLE: Duration = Duration.ofMinutes(1)
        private val AGAIN: Duration = Duration.ofSeconds(5)
        private val log = System.getLogger(Connections::class.java.name)

        fun open(
            folder: Path,
            jar: Class<*>,
        ): Connections {
            val settings = Settings.read(folder.resolve("database.properties"), jar)
            val postgres =
                PGSimpleDataSource().apply {
                    setUrl(settings.text("url"))
                    user = settings.text("user")
                    password = settings.text("password")
                }
            val config =
                HikariConfig().apply {
                    poolName = "network"
                    dataSource = postgres
                    maximumPoolSize = settings.number("connections", 1..MOST)
                    minimumIdle = 1
                    idleTimeout = IDLE.toMillis()
                    connectionTimeout = PATIENCE.toMillis()
                    // A server starts without the database too; only what needs it has to wait.
                    initializationFailTimeout = -1
                }
            return Connections(HikariDataSource(config))
        }

        private const val MOST = 50
    }
}
