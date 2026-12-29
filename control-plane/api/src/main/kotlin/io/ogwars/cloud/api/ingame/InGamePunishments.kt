package io.ogwars.cloud.api.ingame

import io.ogwars.cloud.api.audit.AuditTrail
import io.ogwars.cloud.api.punishments.ActingModerators
import io.ogwars.cloud.api.punishments.Order
import io.ogwars.cloud.api.punishments.PLAYER_PUNISHMENTS_PATH
import io.ogwars.cloud.api.punishments.Punishments
import io.ogwars.cloud.api.punishments.auditDetails
import io.ogwars.cloud.api.web.RefusedException
import io.ogwars.cloud.contracts.NodeErrors
import io.ogwars.cloud.contracts.events.v1.EventMetadata
import io.ogwars.cloud.contracts.node.v1.PunishmentLift
import io.ogwars.cloud.contracts.node.v1.PunishmentOrder
import io.ogwars.cloud.contracts.toInstant
import io.ogwars.cloud.domain.player.Player
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.PunishmentTemplateStore
import io.ogwars.cloud.livestate.toDomain
import io.ogwars.cloud.livestate.toProto
import io.ogwars.cloud.messaging.actor
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import java.util.UUID

/** What in-game moderators order (D-0364). They wait for an answer, so they hear a refusal too. */
@Component
class InGamePunishments(
    private val punishments: Punishments,
    private val templates: PunishmentTemplateStore,
    private val players: PlayerStore,
    private val moderators: ActingModerators,
    private val answers: InGameAnswers,
    private val trail: AuditTrail,
) {
    fun punish(
        event: EventMetadata,
        order: PunishmentOrder,
    ) = answering(event, order.playerName) { player ->
        val given =
            punishments.punish(moderators.inGame(event.actor()), player, order(order), UUID.fromString(event.eventId))
        record(event, "", player, given.auditDetails())
        ({ setPunished(given.toProto()) })
    }

    private fun order(order: PunishmentOrder): Order {
        if (order.hasCustom()) return Order.Custom(order.custom.toDomain())
        return templates.orderBy(order.templateName)
    }

    fun lift(
        event: EventMetadata,
        request: PunishmentLift,
    ) = answering(event, request.playerName) { player ->
        val kind = request.kind.toDomain()
        punishments.lift(moderators.inGame(event.actor()), player.uuid, kind, event.occurredAt.toInstant())
        record(event, "/lift", player, mapOf("kind" to kind.name))
        ({ setLifted(request.kind) })
    }

    private fun answering(
        event: EventMetadata,
        playerName: String,
        act: (Player) -> Outcome,
    ) {
        val player = players.findByName(playerName)
        answers.answer(event, player?.name ?: playerName) {
            act(player ?: throw unknown(NodeErrors.UNKNOWN_PLAYER, "$playerName was never seen"))
        }
    }

    private fun record(
        event: EventMetadata,
        path: String,
        player: Player,
        details: Map<String, String>,
    ) = trail.record(event, "POST $PLAYER_PUNISHMENTS_PATH$path", "players", player.uuid.toString(), details)
}

/** Whoever orders in the game names the template. */
internal fun PunishmentTemplateStore.orderBy(name: String): Order =
    Order.ByTemplate(
        findByName(name)?.value ?: throw unknown(NodeErrors.UNKNOWN_PUNISHMENT, "Nobody made a template $name"),
    )

internal fun unknown(
    reason: String,
    message: String,
) = RefusedException(HttpStatus.NOT_FOUND, reason, message)
