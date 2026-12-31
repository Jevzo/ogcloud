package io.ogwars.cloud.controller.consume

import io.ogwars.cloud.controller.health.SchemaGate
import io.ogwars.cloud.messaging.KafkaComponents
import io.ogwars.cloud.messaging.KafkaSettings
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import org.apache.kafka.common.KafkaException
import org.junit.jupiter.api.Test
import java.time.Clock

class ControllerConsumersStartTest {
    @Test
    fun `consumers that cannot start yet do not call off the next try`() {
        var tryToStart = {}
        var calledOff = false
        val gate =
            SchemaGate { work ->
                tryToStart = work
                AutoCloseable { calledOff = true }
            }
        val components = KafkaComponents(KafkaSettings("kafka.invalid:9092", "controller"), Clock.systemUTC())
        val consumers =
            ControllerConsumers(
                components,
                components.template(),
                gate,
                mockk(),
                mockk(),
                mockk(),
                mockk(),
                mockk(),
                mockk(),
                mockk(),
                mockk(),
                mockk(),
            )
        consumers.start()

        repeat(2) { shouldThrow<KafkaException> { tryToStart() } }

        calledOff shouldBe false
        consumers.isRunning shouldBe true
        consumers.stop()
        calledOff shouldBe true
    }
}
