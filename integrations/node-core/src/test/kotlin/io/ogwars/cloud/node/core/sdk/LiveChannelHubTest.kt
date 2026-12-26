package io.ogwars.cloud.node.core.sdk

import io.ogwars.cloud.contracts.LiveChannelLimits
import io.ogwars.cloud.contracts.node.v1.LiveChannelDelivery
import io.ogwars.cloud.node.client.NodeSession
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class LiveChannelHubTest {
    @Test
    @Timeout(10)
    fun `a listener that blocks holds up no other one`() {
        Executors.newVirtualThreadPerTaskExecutor().use { callbacks ->
            val hub = LiveChannelHub(mockk<NodeSession>(relaxed = true), callbacks)
            val release = CountDownLatch(1)
            val received = CountDownLatch(2)
            hub.subscribe("party") { release.await() }
            hub.subscribe("party") { received.countDown() }

            repeat(2) { hub.deliver(LiveChannelDelivery.newBuilder().setChannel("party").build()) }

            received.await(5, TimeUnit.SECONDS) shouldBe true
            release.countDown()
        }
    }

    @Test
    fun `publishes past the limit stay here instead of holding up the session`() {
        var now = 0L
        val session = mockk<NodeSession>(relaxed = true)
        val hub = LiveChannelHub(session, Runnable::run) { now }

        repeat(1_600) { hub.publish("positions", "p", ByteArray(1)) }
        verify(exactly = LiveChannelLimits.PUBLISHES_PER_SECOND) { session.send(any()) }

        now += TimeUnit.MILLISECONDS.toNanos(500)
        repeat(1_600) { hub.publish("positions", "p", ByteArray(1)) }
        verify(exactly = LiveChannelLimits.PUBLISHES_PER_SECOND * 3 / 2) { session.send(any()) }
    }

    @Test
    fun `refused publishes are reported once a minute with their number`() {
        var now = 0L
        val budget = PublishBudget { now }
        repeat(LiveChannelLimits.PUBLISHES_PER_SECOND) { budget.take() shouldBe true }

        budget.take() shouldBe false
        budget.report() shouldBe 1
        repeat(3) { budget.take() }
        budget.report() shouldBe null
        now += TimeUnit.MINUTES.toNanos(1)
        budget.report() shouldBe 3
    }
}
