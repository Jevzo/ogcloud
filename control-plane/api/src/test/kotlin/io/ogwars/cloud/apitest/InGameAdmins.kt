package io.ogwars.cloud.apitest

import io.ogwars.cloud.contracts.events.v1.AdminOutcome
import io.ogwars.cloud.contracts.internal.v1.AdminChangeRequested
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.audit.ActorType
import io.ogwars.cloud.domain.player.Player
import io.ogwars.cloud.messaging.EventMetadataFactory
import io.ogwars.cloud.messaging.EventPublisher
import io.ogwars.cloud.messaging.KafkaTopics

/** What players ask for in game, as the gateway passes it on, and what they hear back. */
class InGameAdmins(
    private val publisher: EventPublisher,
    private val metadata: EventMetadataFactory,
    private val probe: KafkaProbe,
) {
    fun ask(
        player: Player,
        change: AdminChangeRequested.Builder.() -> Unit,
    ) = publisher.publishAndWait(
        KafkaTopics.ADMIN_CHANGE,
        player.name.lowercase(),
        AdminChangeRequested
            .newBuilder()
            .setMetadata(eventOf(player))
            .apply(change)
            .build(),
    )

    fun eventOf(player: Player) = metadata.create(Actor(ActorType.PLAYER, player.uuid.toString()))

    fun told(
        player: Player,
        outcome: (AdminOutcome) -> Boolean,
    ): Boolean =
        probe.received(KafkaTopics.ADMIN_OUTCOME) {
            val sent = AdminOutcome.parseFrom(it)
            sent.playerUuid == player.uuid.toString() && outcome(sent)
        }
}
