package io.ogwars.cloud.api.ingame

import io.ogwars.cloud.api.npcs.NpcManagement
import io.ogwars.cloud.contracts.internal.v1.NpcChangeRequested
import io.ogwars.cloud.contracts.internal.v1.NpcChangeRequested.ChangeCase
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.livestate.applyTo
import io.ogwars.cloud.livestate.toDomain
import io.ogwars.cloud.messaging.KafkaComponents
import io.ogwars.cloud.messaging.KafkaTopics
import io.ogwars.cloud.messaging.ListenerContainers
import io.ogwars.cloud.messaging.NonRetryableEventException
import io.ogwars.cloud.messaging.protobufContainer
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.stereotype.Component
import java.util.UUID

/** `ogcloud.npc.change`: NPC edits of in-game admins (D-0129). */
@Component
class InGameNpcEdits(
    components: KafkaComponents,
    template: KafkaTemplate<String, ByteArray>,
    private val npcs: NpcManagement,
    private val edits: InGameEdits,
) : ListenerContainers() {
    override val containers =
        listOf(
            components
                .listenerContainerFactory(GROUP, template)
                .protobufContainer(KafkaTopics.NPC_CHANGE, NpcChangeRequested.parser(), ::handle),
        )

    fun handle(change: NpcChangeRequested) =
        applyOrRefuse(change.metadata.eventId) {
            val group = GroupId(change.groupId)
            when (change.changeCase) {
                ChangeCase.CREATE -> {
                    val npc = change.create.toDomain()
                    edits.create(npcs, change.metadata, group, npc.id, npc)
                }

                ChangeCase.UPDATE -> {
                    val id = UUID.fromString(change.update.npcId)
                    edits.update(npcs, change.metadata, group, id, change.update::applyTo)
                }

                ChangeCase.DELETE_NPC_ID -> {
                    edits.delete(npcs, change.metadata, group, UUID.fromString(change.deleteNpcId))
                }

                ChangeCase.CHANGE_NOT_SET, null -> {
                    throw NonRetryableEventException("NPC change ${change.metadata.eventId} carries no change")
                }
            }
        }

    private companion object {
        const val GROUP = "ogcloud-api-npc-changes"
    }
}
