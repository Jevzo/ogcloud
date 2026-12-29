package io.ogwars.cloud.api.ingame

import io.ogwars.cloud.api.audit.AuditTrail
import io.ogwars.cloud.apitest.ApiTest
import io.ogwars.cloud.contracts.KafkaKeys
import io.ogwars.cloud.contracts.events.v1.EventMetadata
import io.ogwars.cloud.contracts.events.v1.HiddenArrival
import io.ogwars.cloud.contracts.events.v1.KillServer
import io.ogwars.cloud.contracts.events.v1.NodeCommand
import io.ogwars.cloud.contracts.events.v1.Punishment
import io.ogwars.cloud.contracts.events.v1.PushTemplate
import io.ogwars.cloud.contracts.events.v1.RequestServer
import io.ogwars.cloud.contracts.events.v1.ServerCommand
import io.ogwars.cloud.contracts.events.v1.StopServer
import io.ogwars.cloud.contracts.events.v1.TransferRequested
import io.ogwars.cloud.contracts.toTimestamp
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.audit.ActorType
import io.ogwars.cloud.domain.privacy.Person
import io.ogwars.cloud.domain.server.T0
import io.ogwars.cloud.domain.store.AuditLogStore
import io.ogwars.cloud.messaging.EventMetadataFactory
import io.ogwars.cloud.messaging.EventPublisher
import io.ogwars.cloud.messaging.KafkaTopics
import com.google.protobuf.Message
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

/** What in-game admins have servers and proxies do stands in the audit log (D-0352). */
@ApiTest
class InGameCommandAuditTest(
    @Autowired private val audit: AuditLogStore,
    @Autowired private val publisher: EventPublisher,
    @Autowired private val metadata: EventMetadataFactory,
) {
    private val admin = by(ActorType.PLAYER, UUID.randomUUID().toString())
    private val server = UUID.randomUUID().toString()
    private val player = UUID.randomUUID().toString()

    /** The audit starts with what comes once Kafka gave it its topics, so the first commands repeat until they stand. */
    @BeforeEach
    fun `wait for the audit to listen`() {
        val first = by(ActorType.PLAYER, UUID.randomUUID().toString())
        runBlocking {
            eventually(WAIT) {
                command(first) { setKill(KillServer.getDefaultInstance()) }
                console(first) { setAll(true) }
                move(first) { setGroupId("lobby") }
                audit.about(Person(first().actor.playerUuid)).map { it.targetType }.toSet() shouldBe
                    setOf("servers", "commands", "players")
            }
        }
    }

    @Test
    fun `an admin's server commands, console commands and moves are recorded like the dashboard's`() {
        command(admin) { setRequest(RequestServer.newBuilder().setGroupId("bedwars")) }
        command(admin) { setStop(StopServer.newBuilder().setReason("why")) }
        command(admin) { setKill(KillServer.getDefaultInstance()) }
        command(admin) { setPushTemplate(PushTemplate.getDefaultInstance()) }
        console(admin) { setAll(true) }
        console(admin) { setServerId(server) }
        console(admin) { setGroupId("bedwars") }
        move(admin) { setGroupId("bedwars") }
        move(admin) { setServerId(server) }

        entries(admin, count = 9) shouldContainExactlyInAnyOrder
            listOf(
                Recorded("POST /api/v1/servers", "servers", server, mapOf("groupId" to "bedwars")),
                Recorded("POST /api/v1/servers/{id}/stop", "servers", server),
                Recorded("POST /api/v1/servers/{id}/kill", "servers", server),
                Recorded("POST /api/v1/servers/{id}/template-push", "servers", server),
                Recorded("POST /api/v1/commands", "commands", "all", mapOf("command" to "say hi")),
                Recorded("POST /api/v1/commands", "servers", server, mapOf("command" to "say hi")),
                Recorded("POST /api/v1/commands", "groups", "bedwars", mapOf("command" to "say hi")),
                Recorded("POST /api/v1/players/{uuid}/transfer", "players", player, mapOf("groupId" to "bedwars")),
                Recorded("POST /api/v1/players/{uuid}/transfer", "players", player, mapOf("serverId" to server)),
            )
    }

    @Test
    fun `a command told twice stands once, as of when it was given`() {
        val once = admin().toBuilder().setOccurredAt(T0.toTimestamp()).build()

        repeat(2) { command({ once }) { setStop(StopServer.getDefaultInstance()) } }
        command(admin) { setKill(KillServer.getDefaultInstance()) }

        entries(admin, count = 2).map { it.action } shouldContainExactlyInAnyOrder
            listOf("POST /api/v1/servers/{id}/stop", "POST /api/v1/servers/{id}/kill")
        val stop = audit.about(Person(once.actor.playerUuid)).single { it.id == UUID.fromString(once.eventId) }
        stop.occurredAt shouldBe T0
    }

    @Test
    fun `the dashboard's commands and what plugins and the platform do are not recorded here`() {
        val user = by(ActorType.USER, UUID.randomUUID().toString())
        val plugin = by(ActorType.SYSTEM, "server $server")
        for (actor in listOf(user, plugin)) {
            command(actor) { setStop(StopServer.getDefaultInstance()) }
            console(actor) { setServerId(server) }
            move(actor) { setServerId(server) }
        }
        // A kick, and joining a player, are recorded where the API decided them (D-0363, D-0364).
        move(admin) { setPunishment(Punishment.getDefaultInstance()) }
        move(admin) { setServerId(server).setHiddenArrival(HiddenArrival.getDefaultInstance()) }
        // The same keys, so these come last.
        command(admin) { setStop(StopServer.getDefaultInstance()) }
        console(admin) { setServerId(server) }
        move(admin) { setServerId(server) }

        entries(admin, count = 3)
        audit.about(Person(server)).map { it.actor.type }.toSet() shouldBe setOf(ActorType.PLAYER)
    }

    @Test
    fun `what cannot be recorded does not hold up the next command`() {
        console(admin) { clearTarget() }
        console(admin) { setAll(true) }
        console(admin) { setServerId("no-uuid") }

        entries(admin, count = 2).map { it.targetId } shouldContainExactlyInAnyOrder listOf("all", "no-uuid")
    }

    @Test
    fun `what a newer or broken gateway lets through does not hold up the next command either`() {
        console(admin) { setServerId("a\u0000b" + "c".repeat(5_000)) }
        console(admin) { setAll(true) }
        move(admin) { setGroupId("bedwars").setRoutingStrategyValue(99) }
        move(admin) { setServerId(server) }

        val recorded = entries(admin, count = 4)
        recorded.map { it.targetType } shouldContainExactlyInAnyOrder
            listOf("servers", "commands", "players", "players")
        recorded.single { it.targetType == "servers" }.targetId.length shouldBe AuditTrail.MAX_TARGET + 1
        recorded.filter { it.targetType == "players" }.map { it.details } shouldContainExactlyInAnyOrder
            listOf(mapOf("groupId" to "bedwars"), mapOf("serverId" to server))
    }

    private data class Recorded(
        val action: String,
        val targetType: String,
        val targetId: String,
        val details: Map<String, String> = emptyMap(),
    )

    private fun entries(
        by: () -> EventMetadata,
        count: Int,
    ): List<Recorded> =
        runBlocking {
            eventually(WAIT) {
                audit.about(Person(by().actor.playerUuid)).also { it.size shouldBe count }
            }.map { Recorded(it.action, it.targetType, it.targetId, it.metadata) }
        }

    private fun by(
        type: ActorType,
        id: String,
    ): () -> EventMetadata = { metadata.create(Actor(type, id)) }

    private fun command(
        by: () -> EventMetadata,
        command: ServerCommand.Builder.() -> Unit,
    ) = publish(
        KafkaTopics.SERVER_COMMAND,
        server,
        ServerCommand
            .newBuilder()
            .setMetadata(by())
            .setServerId(server)
            .apply(command)
            .build(),
    )

    private fun console(
        by: () -> EventMetadata,
        target: NodeCommand.Builder.() -> Unit,
    ) {
        val command =
            NodeCommand
                .newBuilder()
                .setMetadata(by())
                .setCommand("say hi")
                .apply(target)
        val key = command.serverId.ifEmpty { command.groupId }.ifEmpty { KafkaKeys.ALL_NODES }
        publish(KafkaTopics.NODE_COMMAND, key, command.build())
    }

    private fun move(
        by: () -> EventMetadata,
        destination: TransferRequested.Builder.() -> Unit,
    ) = publish(
        KafkaTopics.PLAYER_TRANSFER,
        player,
        TransferRequested
            .newBuilder()
            .setMetadata(by())
            .setPlayerUuid(player)
            .apply(destination)
            .build(),
    )

    private fun publish(
        topic: String,
        key: String,
        event: Message,
    ) = publisher.publishAndWait(topic, key, event)

    private companion object {
        val WAIT = 30.seconds
    }
}
