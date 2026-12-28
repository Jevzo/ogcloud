package io.ogwars.cloud.api.ingame

import io.ogwars.cloud.api.portals.PortalManagement
import io.ogwars.cloud.contracts.internal.v1.PortalChangeRequested
import io.ogwars.cloud.contracts.internal.v1.PortalChangeRequested.ChangeCase
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.store.NameTakenException
import io.ogwars.cloud.livestate.applyTo
import io.ogwars.cloud.livestate.toDomain
import io.ogwars.cloud.messaging.KafkaComponents
import io.ogwars.cloud.messaging.KafkaTopics
import io.ogwars.cloud.messaging.ListenerContainers
import io.ogwars.cloud.messaging.NonRetryableEventException
import io.ogwars.cloud.messaging.protobufContainer
import org.slf4j.LoggerFactory
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.stereotype.Component
import java.util.UUID

/** `ogcloud.portal.change`: portals that in-game admins draw and edit (D-0361). */
@Component
class InGamePortalEdits(
    components: KafkaComponents,
    template: KafkaTemplate<String, ByteArray>,
    private val portals: PortalManagement,
    private val edits: InGameEdits,
) : ListenerContainers() {
    override val containers =
        listOf(
            components
                .listenerContainerFactory(GROUP, template)
                .protobufContainer(KafkaTopics.PORTAL_CHANGE, PortalChangeRequested.parser(), ::handle),
        )

    private val log = LoggerFactory.getLogger(javaClass)

    /** Of two admins who take a name in the same moment, the later one keeps the drawing in game, so nothing is lost. */
    fun handle(change: PortalChangeRequested) =
        try {
            apply(change)
        } catch (e: NameTakenException) {
            log.info("In-game change {} was not saved: {}", change.metadata.eventId, e.message)
        }

    private fun apply(change: PortalChangeRequested) {
        val (event, group) = change.metadata to change.groupId
        applyOrRefuse(event.eventId) {
            when (change.changeCase) {
                ChangeCase.CREATE -> {
                    val portal = change.create.toDomain()
                    edits.create(portals, event, GroupId(group), portal.id, portal)
                }

                ChangeCase.UPDATE -> {
                    val patch = change.update
                    edits.update(portals, event, GroupId(group), UUID.fromString(patch.portalId), patch::applyTo)
                }

                ChangeCase.DELETE_PORTAL_ID -> {
                    edits.delete(portals, event, GroupId(group), UUID.fromString(change.deletePortalId))
                }

                ChangeCase.CHANGE_NOT_SET, null -> {
                    throw NonRetryableEventException("Portal change ${event.eventId} carries no change")
                }
            }
        }
    }

    private companion object {
        const val GROUP = "ogcloud-api-portal-changes"
    }
}
