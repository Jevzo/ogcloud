package io.ogwars.cloud.controller.lifecycle

import io.ogwars.cloud.contracts.events.v1.AlertRaised
import io.ogwars.cloud.contracts.events.v1.ServerLifecycleChanged
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.runtime.RuntimeProfile
import io.ogwars.cloud.domain.server.ServerState
import io.ogwars.cloud.domain.server.server
import io.ogwars.cloud.messaging.EventMetadataFactory
import io.ogwars.cloud.messaging.EventPublisher
import com.google.protobuf.Message
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CompletableFuture
import io.ogwars.cloud.contracts.events.v1.GroupType as EventGroupType
import io.ogwars.cloud.contracts.events.v1.ServerState as EventServerState

class KafkaServerEventsTest {
    private val sent = slot<Message>()
    private val publisher =
        mockk<EventPublisher> {
            every { publish(any(), any(), capture(sent)) } returns
                CompletableFuture.completedFuture(Unit)
        }
    private val events =
        KafkaServerEvents(
            publisher,
            EventMetadataFactory(Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), {
                UUID.randomUUID()
            }, "test"),
        )

    @Test
    fun `lifecycle events carry what proxies register backends with`() {
        val profile = RuntimeProfile.find("pandaspigot-1.8.8").shouldNotBeNull()
        val running =
            server(state = ServerState.RUNNING, profileId = profile.id, players = 3)
                .copy(host = "10.42.0.7", port = 25565, maxPlayers = 50)

        events.stateChanged(
            ServerChange(running.copy(state = ServerState.STARTING), running),
            Actor.system("test"),
            "heartbeat",
        )

        val event = sent.captured as ServerLifecycleChanged
        event shouldBe
            ServerLifecycleChanged
                .newBuilder()
                .setMetadata(event.metadata)
                .setServerId(running.id.toString())
                .setGroupId(running.groupId.value)
                .setGroupType(EventGroupType.GROUP_TYPE_DYNAMIC)
                .setProfileId(profile.id)
                .setState(EventServerState.SERVER_STATE_RUNNING)
                .setHost("10.42.0.7")
                .setPort(25565)
                .setMaxPlayers(50)
                .setReason("heartbeat")
                .setDisplayName(running.displayName)
                .setProtocol(profile.protocol)
                .build()
    }

    @Test
    fun `a failed save raises an alert that names the server and why`() {
        val serverId = UUID.randomUUID()

        events.saveFailed(GroupId("smp"), serverId, "upload: status 507")

        val alert = sent.captured as AlertRaised
        alert.kind shouldBe "group.save-failed"
        alert.subjectId shouldBe "smp"
        alert.attributesMap shouldBe mapOf("serverId" to serverId.toString(), "reason" to "upload: status 507")
    }
}
