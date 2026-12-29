package io.ogwars.cloud.api.moderation

import io.ogwars.cloud.api.cases.Cases
import io.ogwars.cloud.api.punishments.ActingModerator
import io.ogwars.cloud.api.punishments.Order
import io.ogwars.cloud.api.punishments.PunishmentRight
import io.ogwars.cloud.api.punishments.Punishments
import io.ogwars.cloud.api.web.RefusedException
import io.ogwars.cloud.contracts.events.v1.ChatHeld
import io.ogwars.cloud.contracts.toInstant
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.moderation.ChatRule
import io.ogwars.cloud.domain.player.Player
import io.ogwars.cloud.domain.punishment.Moderator
import io.ogwars.cloud.domain.punishment.PunishmentTemplate
import io.ogwars.cloud.domain.store.ChatRuleStore
import io.ogwars.cloud.domain.store.HeldMessageCounter
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.PunishmentTemplateStore
import io.ogwars.cloud.messaging.KafkaComponents
import io.ogwars.cloud.messaging.KafkaTopics
import io.ogwars.cloud.messaging.ListenerContainers
import io.ogwars.cloud.messaging.protobufContainer
import io.ogwars.cloud.messaging.toUuid
import org.slf4j.LoggerFactory
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import java.util.UUID

/** Punishes whoever keeps writing what a chat rule holds back, which opens a case for the team to look at (D-0366). */
@Service
class HeldMessages(
    private val rules: ChatRuleStore,
    private val templates: PunishmentTemplateStore,
    private val players: PlayerStore,
    private val counter: HeldMessageCounter,
    private val punishments: Punishments,
    private val cases: Cases,
) {
    fun count(held: ChatHeld) {
        val rule = rules.find(held.ruleId.toUuid("rule_id"))?.value?.takeIf { it.enabled } ?: return
        val punishment = rule.punishment ?: return
        val template = templates.find(punishment.templateId)?.value ?: return
        val player = players.find(held.playerUuid.toUuid("player_uuid")) ?: return
        val id = held.metadata.eventId.toUuid("event_id")

        val at = held.metadata.occurredAt.toInstant()
        if (counter.count(rule.id, player.uuid, id, at, punishment.within) < punishment.hits) return
        punish(id, player, rule, template, held)
        counter.forget(rule.id, player.uuid)
    }

    private fun punish(
        id: UUID,
        player: Player,
        rule: ChatRule,
        template: PunishmentTemplate,
        held: ChatHeld,
    ) {
        val serverId = held.serverId.toUuid("server_id")
        try {
            val given =
                punishments.punish(FILTER, player, Order.ByTemplate(template), id) {
                    cases.reportHeldBack(id, player, rule, held.text, serverId).id
                }
            // Read from the punishment: after a crash it stands already, while the team may not have heard of the case.
            val case = given.caseId?.let { cases.get(FILTER.holder, it) } ?: return
            cases.announceReport(FILTER.who.actor, case, rule.name)
        } catch (e: RefusedException) {
            // They are protected, have it already or are gone: their messages are held back all the same.
            log.debug("The rule '{}' does not punish {}: {}", rule.name, player.uuid, e.message)
        }
    }

    private companion object {
        val FILTER =
            ActingModerator(
                Moderator(Actor.system("chat-filter"), "Chat filter"),
                PunishmentRight.entries.toSet() - PunishmentRight.OVERRIDE,
            )
        val log = LoggerFactory.getLogger(HeldMessages::class.java)
    }
}

/** `ogcloud.chat.held`, whose partitions the API replicas share; one player's messages stay in order. */
@Component
class HeldMessageConsumer(
    components: KafkaComponents,
    template: KafkaTemplate<String, ByteArray>,
    messages: HeldMessages,
) : ListenerContainers() {
    override val containers =
        listOf(
            components
                .listenerContainerFactory("ogcloud-api-chat-filter", template)
                .protobufContainer(KafkaTopics.CHAT_HELD, ChatHeld.parser(), messages::count),
        )
}
