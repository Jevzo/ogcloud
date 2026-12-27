package io.ogwars.cloud.api.ingame

import io.ogwars.cloud.api.audit.AuditChanges
import io.ogwars.cloud.api.audit.AuditTrail
import io.ogwars.cloud.api.npcs.NPCS_PATH
import io.ogwars.cloud.api.npcs.NpcManagement
import io.ogwars.cloud.api.npcs.toSettings
import io.ogwars.cloud.contracts.events.v1.EventMetadata
import io.ogwars.cloud.contracts.internal.v1.NpcChangeRequested
import io.ogwars.cloud.contracts.internal.v1.NpcChangeRequested.ChangeCase
import io.ogwars.cloud.contracts.node.v1.NpcPatch
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.npc.Npc
import io.ogwars.cloud.domain.store.ConflictException
import io.ogwars.cloud.domain.store.retryOnStale
import io.ogwars.cloud.livestate.applyTo
import io.ogwars.cloud.livestate.toDomain
import io.ogwars.cloud.messaging.KafkaComponents
import io.ogwars.cloud.messaging.KafkaTopics
import io.ogwars.cloud.messaging.ListenerContainers
import io.ogwars.cloud.messaging.NonRetryableEventException
import io.ogwars.cloud.messaging.actor
import io.ogwars.cloud.messaging.protobufContainer
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * `ogcloud.npc.change`: NPC edits of in-game admins, applied like dashboard edits with the player as the audited
 * actor (D-0129). The gateway checked the admin; an edit only touches NPCs of the group it came from.
 */
@Component
class InGameNpcEdits(
    components: KafkaComponents,
    template: KafkaTemplate<String, ByteArray>,
    private val npcs: NpcManagement,
    private val trail: AuditTrail,
    private val changes: AuditChanges,
) : ListenerContainers() {
    override val containers =
        listOf(
            components
                .listenerContainerFactory(GROUP, template)
                .protobufContainer(KafkaTopics.NPC_CHANGE, NpcChangeRequested.parser(), ::handle),
        )

    fun handle(change: NpcChangeRequested) {
        val actor = change.metadata.actor()
        applyOrRefuse(change.metadata.eventId) {
            val group = GroupId(change.groupId)
            when (change.changeCase) {
                ChangeCase.CREATE -> {
                    val npc = change.create.toDomain().inGroup(group)
                    npcs.create(actor, npc)
                    audit(change.metadata, "POST $NPCS_PATH", npc.id)
                }

                ChangeCase.UPDATE -> {
                    val id = UUID.fromString(change.update.npcId)
                    val details =
                        retryOnStale(ATTEMPTS) { patch(actor, id, group, change.update) }
                            ?: throw ConflictException("NPC $id kept changing; try again")
                    audit(change.metadata, "PUT $NPCS_PATH/{id}", id, details)
                }

                ChangeCase.DELETE_NPC_ID -> {
                    // Already gone: a redelivered delete changes nothing.
                    val npc = npcs.find(UUID.fromString(change.deleteNpcId))?.value?.inGroup(group) ?: return
                    npcs.delete(actor, npc.id)
                    audit(change.metadata, "DELETE $NPCS_PATH/{id}", npc.id)
                }

                ChangeCase.CHANGE_NOT_SET, null -> {
                    throw NonRetryableEventException("NPC change ${change.metadata.eventId} carries no change")
                }
            }
        }
    }

    /** Changes the fields the patch names on what is stored now (D-0140); returns what changed. */
    private fun patch(
        actor: Actor,
        id: UUID,
        group: GroupId,
        patch: NpcPatch,
    ): Map<String, String> {
        val stored = npcs.get(id)
        val updated = npcs.update(actor, stored.revision, patch.applyTo(stored.value.inGroup(group)))
        return changes.between(stored.value.toSettings(), updated.value.toSettings())
    }

    private fun Npc.inGroup(group: GroupId): Npc =
        also { require(groupId == group) { "NPC $id belongs to ${groupId.value}, not ${group.value}" } }

    private fun audit(
        event: EventMetadata,
        action: String,
        id: UUID,
        details: Map<String, String> = emptyMap(),
    ) = trail.record(event, action, TARGET_TYPE, id.toString(), details)

    private companion object {
        const val GROUP = "ogcloud-api-npc-changes"
        const val TARGET_TYPE = "npcs"
        const val ATTEMPTS = 3
    }
}
