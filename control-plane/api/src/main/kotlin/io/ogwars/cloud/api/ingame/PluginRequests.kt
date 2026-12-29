package io.ogwars.cloud.api.ingame

import io.ogwars.cloud.api.cases.Cases
import io.ogwars.cloud.api.punishments.ActingModerator
import io.ogwars.cloud.api.punishments.Punishments
import io.ogwars.cloud.api.web.RefusedException
import io.ogwars.cloud.contracts.NodeErrors
import io.ogwars.cloud.contracts.events.v1.EventMetadata
import io.ogwars.cloud.contracts.internal.v1.PluginRequest
import io.ogwars.cloud.contracts.node.v1.PluginModeration.RequestCase
import io.ogwars.cloud.domain.player.Player
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.PunishmentTemplateStore
import io.ogwars.cloud.messaging.NonRetryableEventException
import io.ogwars.cloud.messaging.actor
import io.ogwars.cloud.messaging.toUuid
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * What plugins ask the moderation for (D-0364). The gateway answered them already, so what is refused here is only logged,
 * such as a punishment that runs already or a kick of somebody who left.
 */
@Component
class PluginRequests(
    private val punishments: Punishments,
    private val cases: Cases,
    private val templates: PunishmentTemplateStore,
    private val players: PlayerStore,
) {
    fun handle(
        event: EventMetadata,
        request: PluginRequest,
    ) {
        val asked = request.moderation
        val name = "Plugin on ${request.groupId}"
        try {
            val uuid = asked.playerUuid.toUuid("player_uuid")
            val player = players.find(uuid) ?: throw unknown(NodeErrors.UNKNOWN_PLAYER, "$uuid was never here")
            apply(event, request, player, name)
        } catch (e: RefusedException) {
            log.info("{} asked for something in vain: {}", name, e.message)
        }
    }

    private fun apply(
        event: EventMetadata,
        request: PluginRequest,
        player: Player,
        name: String,
    ) {
        val id = event.eventId.toUuid("event_id")
        val asked = request.moderation
        when (asked.requestCase) {
            RequestCase.PUNISH_TEMPLATE -> {
                val plugin = ActingModerator.automatic(event.actor(), name)
                punishments.punish(plugin, player, templates.orderBy(asked.punishTemplate), id)
            }

            RequestCase.REPORT_REASON -> {
                val serverId = request.serverId.takeIf(String::isNotEmpty)?.toUuid("server_id")
                cases.reportByPlugin(id, event.actor(), request.groupId, serverId, player, asked.reportReason)
            }

            RequestCase.REQUEST_NOT_SET, null -> {
                throw NonRetryableEventException("$name asks for nothing")
            }
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(PluginRequests::class.java)
    }
}
