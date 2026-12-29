package io.ogwars.cloud.api.ingame

import io.ogwars.cloud.api.audit.AuditTrail
import io.ogwars.cloud.api.live.COMMANDS_PATH
import io.ogwars.cloud.api.live.PLAYERS_PATH
import io.ogwars.cloud.api.live.SERVERS_PATH
import io.ogwars.cloud.api.live.moveDetails
import io.ogwars.cloud.contracts.KafkaKeys
import io.ogwars.cloud.contracts.events.v1.EventMetadata
import io.ogwars.cloud.contracts.events.v1.NodeCommand
import io.ogwars.cloud.contracts.events.v1.RoutingStrategy
import io.ogwars.cloud.contracts.events.v1.ServerCommand
import io.ogwars.cloud.contracts.events.v1.ServerCommand.CommandCase
import io.ogwars.cloud.contracts.events.v1.TransferRequested
import io.ogwars.cloud.livestate.toDomain
import io.ogwars.cloud.messaging.KafkaComponents
import io.ogwars.cloud.messaging.KafkaTopics
import io.ogwars.cloud.messaging.ListenerContainers
import io.ogwars.cloud.messaging.protobufContainer
import com.google.protobuf.Message
import com.google.protobuf.Parser
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.stereotype.Component

/**
 * What in-game admins have servers and proxies do, for the audit log under the dashboard's action names (D-0352): the
 * gateway sends those commands past the API. The dashboard's own are recorded there, what plugins do by themselves is not.
 * Ids stand as they were given, also those of nothing that exists.
 */
@Component
class InGameCommandAudit(
    private val components: KafkaComponents,
    private val template: KafkaTemplate<String, ByteArray>,
    private val trail: AuditTrail,
) : ListenerContainers() {
    override val containers =
        listOf(
            audited("servers", KafkaTopics.SERVER_COMMAND, ServerCommand.parser(), { it.metadata }, ::server),
            audited("console", KafkaTopics.NODE_COMMAND, NodeCommand.parser(), { it.metadata }, ::console),
            audited("moves", KafkaTopics.PLAYER_TRANSFER, TransferRequested.parser(), { it.metadata }, ::move),
        )

    private fun <T : Message> audited(
        name: String,
        topic: String,
        parser: Parser<T>,
        metadata: (T) -> EventMetadata,
        record: (T) -> Unit,
    ) = components
        // Older commands may name people who were erased since (D-0107).
        .listenerContainerFactory("ogcloud-api-audit-$name", template, fromNowOn = true)
        .protobufContainer(topic, parser) { event ->
            // Only the gateway names a player, and only one it has checked.
            if (metadata(event).actor.hasPlayerUuid()) applyOrRefuse(metadata(event).eventId) { record(event) }
        }

    private fun server(command: ServerCommand) {
        fun record(
            path: String,
            details: Map<String, String> = emptyMap(),
        ) = trail.record(command.metadata, "POST $SERVERS_PATH$path", "servers", command.serverId, details)
        when (command.commandCase) {
            CommandCase.REQUEST -> record("", mapOf("groupId" to command.request.groupId))
            CommandCase.STOP -> record("/{id}/stop")
            CommandCase.KILL -> record("/{id}/kill")
            CommandCase.PUSH_TEMPLATE -> record("/{id}/template-push")
            CommandCase.COMMAND_NOT_SET, null -> throw IllegalArgumentException("it names no command")
        }
    }

    private fun console(command: NodeCommand) {
        val (type, id) =
            when (command.targetCase) {
                NodeCommand.TargetCase.ALL -> "commands" to KafkaKeys.ALL_NODES
                NodeCommand.TargetCase.SERVER_ID -> "servers" to command.serverId
                NodeCommand.TargetCase.GROUP_ID -> "groups" to command.groupId
                NodeCommand.TargetCase.TARGET_NOT_SET, null -> throw IllegalArgumentException("it names no target")
            }
        trail.record(command.metadata, "POST $COMMANDS_PATH", type, id, mapOf("command" to command.command))
    }

    private fun move(transfer: TransferRequested) {
        // Recorded where they were decided.
        if (transfer.hasPunishment() || transfer.hasHiddenArrival()) return
        trail.record(
            transfer.metadata,
            "POST $PLAYERS_PATH/{uuid}/transfer",
            "players",
            transfer.playerUuid,
            moveDetails(
                serverId = if (transfer.hasServerId()) transfer.serverId else null,
                groupId = if (transfer.hasGroupId()) transfer.groupId else null,
                // One this release does not know yet is left out.
                routingStrategy =
                    transfer.routingStrategy.takeUnless { it == RoutingStrategy.UNRECOGNIZED }?.toDomain(),
                kickMessage = if (transfer.hasKickMessage()) transfer.kickMessage else null,
            ),
        )
    }
}
