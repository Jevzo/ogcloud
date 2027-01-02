package io.ogwars.cloud.examples.core

import io.ogwars.cloud.examples.core.data.Database
import io.ogwars.cloud.examples.core.data.Migrations
import org.postgresql.ds.PGSimpleDataSource
import org.testcontainers.postgresql.PostgreSQLContainer
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource

/** One PostgreSQL for all tests of a module, with a database of its own for whoever asks. */
object TestDatabase {
    private val container by lazy {
        // Pinned in testing/images.properties (D-0113).
        PostgreSQLContainer(System.getProperty("ogcloud.image.postgres")).also { it.start() }
    }
    private val made = AtomicInteger()

    fun empty(): DataSource {
        val name = "test_${made.incrementAndGet()}"
        source(container.databaseName).connection.use {
            it.createStatement().use { sql ->
                sql.execute("CREATE DATABASE $name")
            }
        }
        return source(name)
    }

    /** A database with the network's tables, whose work is done before `run` returns. */
    fun migrated(): Database =
        Database(empty(), Runnable::run).also { it.migrate(Migrations("network", Migrations::class.java)) }

    private fun source(database: String) =
        PGSimpleDataSource().apply {
            serverNames = arrayOf(container.host)
            portNumbers = intArrayOf(container.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT))
            databaseName = database
            user = container.username
            password = container.password
        }
}
