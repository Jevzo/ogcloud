package io.ogwars.cloud.messaging

import io.ogwars.cloud.contracts.events.v1.JobProgress
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.audit.ActorType
import io.ogwars.cloud.domain.common.IdGenerator
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.maps.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.apache.kafka.common.KafkaException
import org.junit.jupiter.api.Test
import org.springframework.kafka.listener.MessageListenerContainer
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class MessagingUnitTest {
    @Test
    fun `security protocol follows the configured SCRAM and TLS`() {
        val scram = ScramCredentials("ogcloud-api", "p\"w")
        val tls = TlsTrust("/etc/ogcloud/ca.crt")

        KafkaSettings("k:9092", "api").commonProperties() shouldContain ("security.protocol" to "PLAINTEXT")
        KafkaSettings("k:9092", "api", tls = tls).commonProperties() shouldContain ("security.protocol" to "SSL")
        KafkaSettings("k:9092", "api", scram = scram).commonProperties() shouldContain
            ("security.protocol" to "SASL_PLAINTEXT")

        val secure = KafkaSettings("k:9092", "api", scram, tls).commonProperties()
        secure shouldContain ("security.protocol" to "SASL_SSL")
        secure shouldContain ("sasl.mechanism" to "SCRAM-SHA-512")
        secure shouldContain ("ssl.truststore.type" to "PEM")
        secure["sasl.jaas.config"].toString() shouldContain "password=\"p\\\"w\""
    }

    @Test
    fun `metadata carries id, time, producer and actor`() {
        val at = Instant.parse("2026-10-26T12:00:00.5Z")
        val factory =
            EventMetadataFactory(Clock.fixed(at, ZoneOffset.UTC), IdGenerator { UUID(7, 7) }, producer = "api")

        val metadata = factory.create(Actor(ActorType.USER, "u-1"))

        metadata.eventId shouldBe UUID(7, 7).toString()
        metadata.occurredAt.seconds shouldBe at.epochSecond
        metadata.occurredAt.nanos shouldBe 500_000_000
        metadata.producer shouldBe "api"
        metadata.actor.userId shouldBe "u-1"
    }

    @Test
    fun `containers whose start failed can start again`() {
        val components =
            KafkaComponents(KafkaSettings("kafka.invalid:9092", "api"), Clock.fixed(Instant.EPOCH, ZoneOffset.UTC))
        val container =
            components
                .listenerContainerFactory("ogcloud-api-test", components.template())
                .protobufContainer(KafkaTopics.JOB_PROGRESS, JobProgress.parser()) {}
        val listeners = listeners(listOf(container))

        // A second start of a container that counts as running would do nothing, without a word.
        repeat(2) { shouldThrow<KafkaException> { listeners.start() } }

        listeners.isRunning shouldBe false
    }

    @Test
    fun `containers stop together, and the service is through once the last one is`() {
        val ended = mutableListOf<Runnable>()
        val stopping =
            List(3) {
                mockk<MessageListenerContainer> { every { stop(any<Runnable>()) } answers { ended.add(firstArg()) } }
            }
        var through = false

        listeners(stopping).stop { through = true }

        ended shouldHaveSize 3
        ended.dropLast(1).forEach { it.run() }
        through shouldBe false
        ended.last().run()
        through shouldBe true
    }

    @Test
    fun `a container that fails to stop keeps neither the others nor the service`() {
        val failing = mockk<MessageListenerContainer> { every { stop(any<Runnable>()) } throws KafkaException("gone") }
        val next =
            mockk<MessageListenerContainer> {
                every { stop(any<Runnable>()) } answers
                    { firstArg<Runnable>().run() }
            }
        var through = 0

        listeners(listOf(failing, next)).stop { through++ }
        listeners(emptyList()).stop { through++ }

        through shouldBe 2
        verify { next.stop(any<Runnable>()) }
    }

    private fun listeners(all: List<MessageListenerContainer>) =
        object : ListenerContainers() {
            override val containers = all
        }
}
