package io.ogwars.cloud.controller.consume

import io.ogwars.cloud.contracts.events.v1.ChatSaid
import io.ogwars.cloud.contracts.events.v1.ConfigChanged
import io.ogwars.cloud.contracts.events.v1.GameStateChanged
import io.ogwars.cloud.contracts.events.v1.JobRequested
import io.ogwars.cloud.contracts.events.v1.NodeHeartbeat
import io.ogwars.cloud.contracts.events.v1.PlayerActivity
import io.ogwars.cloud.contracts.events.v1.ProxyPlayersSnapshot
import io.ogwars.cloud.contracts.events.v1.ServerCommand
import io.ogwars.cloud.controller.health.SchemaGate
import io.ogwars.cloud.messaging.KafkaComponents
import io.ogwars.cloud.messaging.KafkaTopics
import io.ogwars.cloud.messaging.ListenerContainers
import io.ogwars.cloud.messaging.protobufContainer
import com.google.protobuf.Message
import com.google.protobuf.Parser
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.stereotype.Component

/**
 * The controller's Kafka consumers. They run on every replica (D-0007), each in a consumer group of its own, so partitions
 * spread across replicas and each one's lag is visible on its own. On a schema without what they read, every record
 * would fail and end as a dead letter, so they wait for the migration.
 */
@Component
class ControllerConsumers(
    private val components: KafkaComponents,
    private val template: KafkaTemplate<String, ByteArray>,
    private val schema: SchemaGate,
    commands: ServerCommandHandler,
    heartbeats: HeartbeatHandler,
    gameStates: GameStateHandler,
    activity: PlayerActivityHandler,
    lastSeen: LastSeenHandler,
    chat: ChatSaidHandler,
    snapshots: PlayerSnapshotHandler,
    configChanges: ConfigChangedHandler,
    jobRequests: JobRequestedHandler,
) : ListenerContainers() {
    override val containers =
        listOf(
            container(
                KafkaTopics.SERVER_COMMAND,
                "commands",
                ServerCommand.parser(),
                concurrency = 1,
                commands::handle,
            ),
            container(
                KafkaTopics.NODE_HEARTBEAT,
                "heartbeats",
                NodeHeartbeat.parser(),
                BUSY_TOPIC_CONCURRENCY,
                heartbeats::handle,
            ),
            container(
                KafkaTopics.SERVER_GAMESTATE,
                "gamestates",
                GameStateChanged.parser(),
                concurrency = 1,
                gameStates::handle,
            ),
            container(
                KafkaTopics.PLAYER_ACTIVITY,
                "player-activity",
                PlayerActivity.parser(),
                BUSY_TOPIC_CONCURRENCY,
                activity::handle,
            ),
            container(
                KafkaTopics.PLAYER_ACTIVITY,
                "last-seen",
                PlayerActivity.parser(),
                concurrency = 1,
                lastSeen::handle,
            ),
            container(KafkaTopics.CHAT_SAID, "chat", ChatSaid.parser(), concurrency = 1, chat::handle),
            container(
                KafkaTopics.PLAYER_SNAPSHOT,
                "player-snapshots",
                ProxyPlayersSnapshot.parser(),
                concurrency = 1,
                snapshots::handle,
            ),
            container(
                KafkaTopics.CONFIG_CHANGED,
                "config",
                ConfigChanged.parser(),
                concurrency = 1,
                configChanges::handle,
            ),
            container(KafkaTopics.JOB_REQUESTED, "jobs", JobRequested.parser(), concurrency = 1, jobRequests::handle),
        )
    private var started: AutoCloseable? = null

    override fun start() {
        started = schema.whenMigrated { super.start() }
    }

    override fun stop(callback: Runnable) {
        started?.close()
        started = null
        super.stop(callback)
    }

    // Also while they wait, or Spring would not stop them.
    override fun isRunning() = started != null

    private fun <T : Message> container(
        topic: String,
        name: String,
        parser: Parser<T>,
        concurrency: Int,
        handle: (T) -> Unit,
    ) = components
        .listenerContainerFactory("$GROUP_PREFIX-$name", template, concurrency = concurrency)
        .protobufContainer(topic, parser, handle)

    private companion object {
        /** Matches the ACL prefix generated for the controller (ogcloud-controller). */
        const val GROUP_PREFIX = "ogcloud-controller"

        /** Heartbeats and player activity have 24 partitions and the most traffic. */
        const val BUSY_TOPIC_CONCURRENCY = 3
    }
}
