package io.ogwars.cloud.controller.readmodel

import io.ogwars.cloud.contracts.events.v1.GroupUpdated
import io.ogwars.cloud.contracts.events.v1.NodeBroadcast
import io.ogwars.cloud.messaging.EventMetadataFactory
import io.ogwars.cloud.messaging.EventPublisher
import io.ogwars.cloud.messaging.KafkaTopics
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CompletableFuture

class NodeBroadcastsTest {
    private var kafkaIsAway = true
    private val taken = mutableListOf<NodeBroadcast>()
    private val retries = ArrayDeque<Runnable>()
    private val publisher =
        mockk<EventPublisher> {
            every { publish(KafkaTopics.NODE_BROADCAST, any(), any()) } answers {
                if (kafkaIsAway) {
                    CompletableFuture.failedFuture(IllegalStateException("Kafka is away"))
                } else {
                    taken += thirdArg<NodeBroadcast>()
                    CompletableFuture.completedFuture(Unit)
                }
            }
        }
    private val broadcasts =
        KafkaNodeBroadcasts(
            publisher,
            EventMetadataFactory(Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), { UUID.randomUUID() }, "controller"),
        ) { retries += it }

    @Test
    fun `an update Kafka did not take is sent until it does, the newest one of each subject`() {
        broadcasts.group(lobby(version = 1, maintenance = true))
        broadcasts.permissionGroup("default", version = 3, deleted = false)
        broadcasts.group(lobby(version = 2, maintenance = false))
        retryAll()
        taken.shouldBeEmpty()

        kafkaIsAway = false
        retryAll()

        taken.map { it.subjectId to it.group.version } shouldContainExactly listOf("default" to 0L, "lobby" to 2L)
        retries.shouldBeEmpty()
    }

    private fun retryAll() = List(retries.size) { retries.removeFirst() }.forEach(Runnable::run)

    private fun lobby(
        version: Long,
        maintenance: Boolean,
    ): GroupUpdated =
        GroupUpdated
            .newBuilder()
            .setGroupId("lobby")
            .setVersion(version)
            .setMaintenance(maintenance)
            .build()
}
