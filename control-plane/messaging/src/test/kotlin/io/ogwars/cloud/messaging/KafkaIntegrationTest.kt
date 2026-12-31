package io.ogwars.cloud.messaging

import io.ogwars.cloud.contracts.events.v1.RequestServer
import io.ogwars.cloud.contracts.events.v1.ServerCommand
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.common.IdGenerator
import io.ogwars.cloud.domain.common.OutageDetector
import com.google.protobuf.InvalidProtocolBufferException
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.apache.kafka.clients.admin.Admin
import org.apache.kafka.clients.consumer.Consumer
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.serialization.ByteArrayDeserializer
import org.apache.kafka.common.serialization.StringDeserializer
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer
import org.springframework.kafka.listener.ConsumerAwareRebalanceListener
import org.springframework.kafka.listener.MessageListener
import org.testcontainers.kafka.KafkaContainer
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class KafkaIntegrationTest {
    private val kafka = KafkaContainer(KAFKA_IMAGE).also { it.start() }
    private val settings = KafkaSettings(kafka.bootstrapServers, clientId = "test")
    private val failedAttempts = LinkedBlockingQueue<FailedAttempt>()
    private val lostRecords = LinkedBlockingQueue<String>()
    private val components =
        KafkaComponents(
            settings,
            Clock.systemUTC(),
            listOf(OutageDetector { it is DependencyAway }),
            { lostRecords.add(it) },
        ) {
            failedAttempts.add(it)
        }
    private val template: KafkaTemplate<String, ByteArray> = components.template()
    private val publisher = EventPublisher(template)
    private val ids = AtomicLong()
    private val metadata =
        EventMetadataFactory(
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC),
            IdGenerator { UUID(0, ids.incrementAndGet()) },
            "test",
        )
    private val fastRetry = RetryPolicy(initialInterval = Duration.ofMillis(10), maxAttempts = 3)
    private val groups = AtomicInteger()
    private val containers = mutableListOf<ConcurrentMessageListenerContainer<String, ByteArray>>()

    @AfterEach
    fun stopListeners() {
        // Without waiting: an idle one ends only with its last fetch, and every test has groups of its own.
        containers.forEach { it.stop {} }
        containers.clear()
        lostRecords.clear()
    }

    @AfterAll
    fun stop() {
        template.destroy()
        kafka.stop()
    }

    @Test
    fun `events round-trip as Protobuf`() {
        val sent = request("lobby")
        val received = LinkedBlockingQueue<ServerCommand>()
        listen(KafkaTopics.SERVER_COMMAND, only = sent.serverId) { received.add(it.decode(ServerCommand.parser())) }

        publisher.publishAndWait(KafkaTopics.SERVER_COMMAND, sent.serverId, sent)

        received.poll(WAIT_SECONDS, TimeUnit.SECONDS) shouldBe sent
    }

    @Test
    fun `a broadcast listener skips what came before it and failures it meets`() {
        val topic = "ogcloud.test.broadcast"
        template.send(topic, "old", byteArrayOf()).get()
        val received = LinkedBlockingQueue<String>()
        val container = components.broadcastContainerFactory("ogcloud-test-broadcast").createContainer(topic)
        container.setupMessageListener(
            MessageListener<String, ByteArray> {
                if (it.key() == "broken") error("cannot handle")
                received.add(it.key())
            },
        )
        // The listener sees what comes after the log's end as its consumer looks it up, which happens after the
        // assignment; looking it up in the assignment callback fixes that point before the test sends anything.
        val positioned = CountDownLatch(1)
        container.containerProperties.setConsumerRebalanceListener(
            object : ConsumerAwareRebalanceListener {
                override fun onPartitionsAssigned(
                    consumer: Consumer<*, *>,
                    partitions: Collection<TopicPartition>,
                ) {
                    partitions.forEach { consumer.position(it) }
                    positioned.countDown()
                }
            },
        )
        containers.add(container)
        container.start()
        // A fresh broker's first group join also creates its offsets topic, which can take a while.
        positioned.await(JOIN_SECONDS, TimeUnit.SECONDS) shouldBe true

        template.send(topic, "broken", byteArrayOf()).get()
        template.send(topic, "new", byteArrayOf()).get()

        received.poll(WAIT_SECONDS, TimeUnit.SECONDS) shouldBe "new"
        received shouldNotContain "old"
    }

    @Test
    fun `a group from now on leaves out what came before it, but nothing that comes while it is away`() {
        val group = "ogcloud-test-from-now-on"
        val topic = "ogcloud.test.from-now-on"
        template.send(topic, "old", byteArrayOf()).get()
        val received = LinkedBlockingQueue<String>()
        val factory = components.listenerContainerFactory(group, template, fromNowOn = true)

        fun listening() =
            factory.createContainer(topic).also { container ->
                container.setupMessageListener(MessageListener<String, ByteArray> { received.add(it.key()) })
                containers.add(container)
                container.start()
            }
        val first = listening()
        // It heard nothing yet when it stops, so only where it started tells the next one where to go on.
        awaitOffset(group, TopicPartition(topic, 0)) shouldBe 1
        first.stop()
        template.send(topic, "meanwhile", byteArrayOf()).get()
        listening()

        received.poll(JOIN_SECONDS, TimeUnit.SECONDS) shouldBe "meanwhile"
    }

    @Test
    fun `failing records are retried, then parked in the dead-letter topic`() {
        val sent = request("bedwars")
        val attempts = AtomicInteger()
        listen(KafkaTopics.SERVER_COMMAND, attempts, only = sent.serverId) {
            throw IllegalStateException("controller unavailable")
        }

        publisher.publishAndWait(KafkaTopics.SERVER_COMMAND, sent.serverId, sent)

        val parked = readOne(KafkaTopics.SERVER_COMMAND_DLT, sent.serverId).shouldNotBeNull()
        ServerCommand.parseFrom(parked) shouldBe sent
        attempts.get() shouldBe fastRetry.maxAttempts
        lostRecords.poll(WAIT_SECONDS, TimeUnit.SECONDS) shouldBe KafkaTopics.SERVER_COMMAND
    }

    // An admin's stop was answered with 202, so it may not vanish because Valkey was failing over (D-0327).
    @Test
    fun `a command waits for the end of an outage, but not for that of a bug`() {
        val sent = request("bedwars")
        val attempts = AtomicInteger()
        val outage = 2..fastRetry.maxAttempts + 2
        // Clients often throw one class for both, so the class alone must not decide.
        listen(KafkaTopics.SERVER_COMMAND, attempts, only = sent.serverId) {
            throw IllegalStateException("cannot stop it", if (attempts.get() in outage) DependencyAway() else null)
        }

        publisher.publishAndWait(KafkaTopics.SERVER_COMMAND, sent.serverId, sent)

        readOne(KafkaTopics.SERVER_COMMAND_DLT, sent.serverId).shouldNotBeNull()
        attempts.get() shouldBeGreaterThan outage.last
    }

    @Test
    fun `malformed records skip retries`() {
        val attempts = AtomicInteger()
        listen(KafkaTopics.SERVER_COMMAND, attempts, only = "garbage") { it.decode(ServerCommand.parser()) }

        template.send(KafkaTopics.SERVER_COMMAND, "garbage", byteArrayOf(0x0a, 0x7f, 0x01)).get()

        readOne(KafkaTopics.SERVER_COMMAND_DLT, "garbage").shouldNotBeNull()
        attempts.get() shouldBe 1
    }

    @Test
    fun `topics without a dead-letter topic skip non-retryable records and move on`() {
        val processed = LinkedBlockingQueue<String>()
        listen(KafkaTopics.SERVER_LIFECYCLE) {
            if (it.key() == "poison") throw NonRetryableEventException("cannot apply")
            processed.add(it.key())
        }

        template.send(KafkaTopics.SERVER_LIFECYCLE, "poison", byteArrayOf()).get()
        template.send(KafkaTopics.SERVER_LIFECYCLE, "healthy", byteArrayOf()).get()

        processed.poll(WAIT_SECONDS, TimeUnit.SECONDS) shouldBe "healthy"
        lostRecords.poll(WAIT_SECONDS, TimeUnit.SECONDS) shouldBe KafkaTopics.SERVER_LIFECYCLE
    }

    @Test
    fun `topics without a dead-letter topic give up on data that a store refuses or nobody can read`() {
        val attempts = AtomicInteger()
        val processed = LinkedBlockingQueue<String>()
        val reasons =
            mapOf(
                "refused" to DataIntegrityViolationException("invalid byte"),
                // An IOException by its class, but no outage.
                "damaged" to InvalidProtocolBufferException("truncated"),
            )
        listen(KafkaTopics.SCALING_DECIDED, attempts) {
            reasons[it.key()]?.let { reason -> throw IllegalStateException(reason) }
            processed.add(it.key())
        }

        // One key's partition may differ from the other's, so all name the same one.
        (reasons.keys + "healthy").forEach {
            template.send(ProducerRecord(KafkaTopics.SCALING_DECIDED, 0, it, byteArrayOf())).get()
        }

        processed.poll(WAIT_SECONDS, TimeUnit.SECONDS) shouldBe "healthy"
        attempts.get() shouldBe reasons.size * fastRetry.maxAttempts + 1
        repeat(reasons.size) {
            lostRecords.poll(WAIT_SECONDS, TimeUnit.SECONDS) shouldBe KafkaTopics.SCALING_DECIDED
        }
    }

    @Test
    fun `topics without a dead-letter topic keep retrying until the dependency recovers`() {
        val attempts = AtomicInteger()
        val failuresBeforeRecovery = fastRetry.maxAttempts + 2
        val processed = LinkedBlockingQueue<String>()
        listen(KafkaTopics.ALERT_RAISED, attempts, only = "outage") {
            if (attempts.get() <= failuresBeforeRecovery) throw IllegalStateException("valkey failing over")
            processed.add(it.key())
        }

        template.send(KafkaTopics.ALERT_RAISED, "outage", byteArrayOf()).get()

        processed.poll(WAIT_SECONDS, TimeUnit.SECONDS) shouldBe "outage"
        attempts.get() shouldBe failuresBeforeRecovery + 1
        // Every failed attempt is reported with its error, so a record retried forever never fails silently.
        val reported = generateSequence { failedAttempts.poll() }.filter { it.record.key() == "outage" }.toList()
        reported.map { it.attempt } shouldBe (1..failuresBeforeRecovery).toList()
        reported.map { it.error?.message }.distinct() shouldBe listOf("valkey failing over")
    }

    private class DependencyAway : RuntimeException("valkey failing over")

    private fun request(group: String): ServerCommand =
        ServerCommand
            .newBuilder()
            .setMetadata(metadata.create(Actor.system("test")))
            .setServerId(UUID.randomUUID().toString())
            .setRequest(RequestServer.newBuilder().setGroupId(group))
            .build()

    private fun listen(
        topic: String,
        attempts: AtomicInteger = AtomicInteger(),
        only: String? = null,
        handler: (org.apache.kafka.clients.consumer.ConsumerRecord<String, ByteArray>) -> Unit,
    ) {
        val factory =
            components.listenerContainerFactory(
                "ogcloud-test-${groups.incrementAndGet()}",
                template,
                fastRetry,
            )
        val container: ConcurrentMessageListenerContainer<String, ByteArray> = factory.createContainer(topic)
        container.setupMessageListener(
            MessageListener<String, ByteArray> {
                // Records of other tests share the topic; each test only handles its own key.
                if (only == null || it.key() == only) {
                    attempts.incrementAndGet()
                    handler(it)
                }
            },
        )
        containers.add(container)
        container.start()
    }

    /** The offset [group] goes on from in [partition], once it has one. */
    private fun awaitOffset(
        group: String,
        partition: TopicPartition,
    ): Long? =
        Admin.create(settings.commonProperties()).use { admin ->
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(JOIN_SECONDS)
            generateSequence {
                Thread.sleep(POLL_MILLIS)
                admin
                    .listConsumerGroupOffsets(group)
                    .partitionsToOffsetAndMetadata()
                    .get()[partition]
                    ?.offset()
                    ?: NO_OFFSET
            }.takeWhile { System.nanoTime() < deadline }.firstOrNull { it != NO_OFFSET }
        }

    /** Reads the first record with [key] from [topic], or null when none arrives in time. */
    private fun readOne(
        topic: String,
        key: String,
    ): ByteArray? {
        val properties =
            settings.commonProperties() +
                mapOf(
                    ConsumerConfig.GROUP_ID_CONFIG to "ogcloud-test-reader-${groups.incrementAndGet()}",
                    ConsumerConfig.AUTO_OFFSET_RESET_CONFIG to "earliest",
                    ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG to StringDeserializer::class.java,
                    ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG to ByteArrayDeserializer::class.java,
                )
        KafkaConsumer<String, ByteArray>(properties).use { consumer ->
            consumer.subscribe(listOf(topic))
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS)
            while (System.nanoTime() < deadline) {
                consumer.poll(Duration.ofMillis(POLL_MILLIS)).firstOrNull { it.key() == key }?.let { return it.value() }
            }
        }
        return null
    }

    private companion object {
        const val WAIT_SECONDS = 30L
        const val POLL_MILLIS = 250L
        const val JOIN_SECONDS = 90L
        const val NO_OFFSET = -1L
    }
}
