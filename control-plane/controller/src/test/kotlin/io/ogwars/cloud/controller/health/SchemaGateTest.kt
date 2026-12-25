package io.ogwars.cloud.controller.health

import io.ogwars.cloud.persistence.SchemaVersionProbe
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

class SchemaGateTest {
    private val looks = CountDownLatch(2)
    private val migrated = AtomicBoolean(false)
    private val worked = AtomicBoolean(false)
    private val probe =
        mockk<SchemaVersionProbe> {
            every { requiredVersion } returns REQUIRED
            every { isReached(any()) } answers { firstArg<Int?>() == REQUIRED }
            every { appliedVersion() } answers {
                looks.countDown()
                // The first look finds no database, the second one an old schema.
                check(looks.count == 0L) { "no database" }
                if (migrated.get()) REQUIRED else REQUIRED - 1
            }
        }

    @Test
    fun `work waits for the database and its migration`() {
        PollingSchemaGate(probe).whenMigrated { worked.set(true) }
        looks.await(PATIENCE.inWholeSeconds, TimeUnit.SECONDS) shouldBe true
        worked.get() shouldBe false

        migrated.set(true)

        runBlocking { eventually(PATIENCE) { worked.get() shouldBe true } }
    }

    @Test
    fun `closed before the migration, the work never runs`() {
        val finished = CountDownLatch(1)
        every { probe.appliedVersion() } answers {
            finished.await()
            REQUIRED
        }
        val waiting = PollingSchemaGate(probe).whenMigrated { worked.set(true) }

        waiting.close()
        finished.countDown()

        // A second gate's work runs after the first one had the same chance.
        PollingSchemaGate(probe).whenMigrated { migrated.set(true) }
        runBlocking { eventually(PATIENCE) { migrated.get() shouldBe true } }
        worked.get() shouldBe false
    }

    @Test
    fun `work that fails is tried again`() {
        migrated.set(true)
        val tries = AtomicInteger()

        PollingSchemaGate(probe).whenMigrated {
            check(tries.incrementAndGet() > 1) { "Kafka's name does not resolve yet" }
            worked.set(true)
        }

        runBlocking { eventually(PATIENCE) { worked.get() shouldBe true } }
    }

    private companion object {
        const val REQUIRED = 8
        val PATIENCE = 20.seconds
    }
}
