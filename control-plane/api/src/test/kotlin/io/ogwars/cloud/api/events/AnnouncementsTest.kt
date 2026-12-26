package io.ogwars.cloud.api.events

import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.permission.PlayerRank
import io.ogwars.cloud.messaging.EventMetadataFactory
import io.ogwars.cloud.messaging.EventPublisher
import io.ogwars.cloud.messaging.PublishException
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertTimeoutPreemptively
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList

/** The change is saved before it is announced, so nobody waits for a Kafka that is away. */
class AnnouncementsTest {
    private val publisher = mockk<EventPublisher>()
    private val metadata =
        EventMetadataFactory(Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), { UUID.randomUUID() }, "test")
    private val announcements = Announcements(publisher, metadata)
    private val admin = Actor.system("test")

    @AfterEach
    fun stop() = announcements.stop()

    @Test
    fun `any number of ranks costs one wait while Kafka is away`() {
        every { publisher.publish(any(), any(), any()) } returns CompletableFuture()

        assertTimeoutPreemptively(Announcements.PATIENCE.multipliedBy(5)) {
            announcements.playerRanks(admin, List(1_000) { PlayerRank(UUID.randomUUID(), "default", null) })
        }
    }

    @Test
    fun `announcements leave in the order they were made, and one that fails holds up nothing`() {
        val sent = CopyOnWriteArrayList<String>()
        every { publisher.publish(any(), any(), any()) } answers {
            sent += secondArg<String>()
            if (sent.size == 1) {
                CompletableFuture.failedFuture(PublishException("Publishing failed", IllegalStateException("away")))
            } else {
                CompletableFuture.completedFuture(Unit)
            }
        }

        announcements.group(admin, GroupId("lobby"))
        announcements.group(admin, GroupId("bedwars"))
        announcements.group(admin, GroupId("smp"))

        sent shouldContainExactly listOf("lobby", "bedwars", "smp")
    }
}
