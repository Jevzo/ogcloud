package io.ogwars.cloud.examples.core

import io.ogwars.cloud.examples.core.data.Database
import io.ogwars.cloud.examples.core.data.Migrations
import io.ogwars.cloud.examples.core.data.query
import io.ogwars.cloud.examples.core.data.update
import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors

class MigrationsTest {
    private val source = TestDatabase.empty()
    private val network = Migrations("network", Migrations::class.java)

    @Test
    fun `servers that start together make the tables once`() {
        Executors.newFixedThreadPool(SERVERS).use { threads ->
            val database = Database(source, threads)
            CompletableFuture.allOf(*Array(SERVERS) { database.run(network::run) }).join()
        }
        source.connection.use { connection ->
            connection.query("SELECT part, version FROM migrations") { getString(1) to getInt(2) } shouldBe
                listOf("network" to 1)
        }
    }

    @Test
    fun `a part without files needs nothing`() {
        Database(source, Runnable::run).migrate(Migrations("nobody", Migrations::class.java))
    }

    @Test
    fun `a failure undoes the whole transaction`() {
        val database = Database(source, Runnable::run)
        database.run { it.update("CREATE TABLE things (name text)") }.join()
        shouldThrowAny {
            database
                .run {
                    it.update("INSERT INTO things VALUES ('half')")
                    error("broken")
                }.join()
        }
        database.run { it.query("SELECT 1 FROM things") {} }.join().size shouldBe 0
    }

    private companion object {
        const val SERVERS = 8
    }
}
