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

    /** Makes the tables of [parts], now or as soon as the database answers. Until then whatever asks for them fails. */
    fun prepare(vararg parts: Migrations) {
        executor.execute {
            while (true) {
                try {
                    parts.forEach(::migrate)
                    return@execute
                } catch (e: SQLException) {
                    log.log(System.Logger.Level.WARNING, "The database does not answer yet, or refuses: ${e.message}")
                    Thread.sleep(AGAIN)
                }
            }
        }
    }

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

    private companion object {
        val AGAIN: Duration = Duration.ofSeconds(5)
        val log: System.Logger = System.getLogger(Database::class.java.name)
    }
}

/** Threads for a plugin's work on the database, cheap enough to have one for each question. */
class Workers :
    Executor,
    AutoCloseable {
    private val threads = Executors.newVirtualThreadPerTaskExecutor()

    override fun execute(work: Runnable) = threads.execute(work)

    /** Lets what is under way finish, such as the coins of a round that just ended. */
    override fun close() {
        threads.shutdown()
        if (!threads.awaitTermination(PATIENCE.toMillis(), TimeUnit.MILLISECONDS)) threads.shutdownNow()
    }

    private companion object {
        val PATIENCE: Duration = Duration.ofSeconds(3)
    }
}

/** The connections of one server or proxy to PostgreSQL, from the plugin's `database.properties`. */
class Connections private constructor(
    private val pool: HikariDataSource,
) : AutoCloseable {
    private val workers = Workers()

    val database = Database(pool, workers)

    override fun close() {
        workers.close()
        pool.close()
    }

    companion object {
        /** So that nobody waits long for an answer while the database is away. */
        private val PATIENCE: Duration = Duration.ofSeconds(3)
        private val IDLE: Duration = Duration.ofMinutes(1)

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
