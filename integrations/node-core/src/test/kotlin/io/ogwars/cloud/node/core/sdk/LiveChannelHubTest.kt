package io.ogwars.cloud.node.core.sdk

import io.ogwars.cloud.contracts.node.v1.LiveChannelDelivery
import io.ogwars.cloud.node.client.NodeSession
import io.kotest.matchers.shouldBe
import io.mockk.mockk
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
}
