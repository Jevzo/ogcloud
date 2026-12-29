package io.ogwars.cloud.controller.consume

import io.ogwars.cloud.contracts.events.v1.ConfigChanged
import io.ogwars.cloud.contracts.events.v1.ConfigChanged.ChangeCase
import io.ogwars.cloud.controller.readmodel.PlayerPermissions
import io.ogwars.cloud.controller.readmodel.ReadModelSync
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.messaging.toGroupId
import io.ogwars.cloud.messaging.toUuid
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * `ogcloud.config.changed`: reloads the entity from PostgreSQL, refreshes its read model and tells the nodes.
 * Each subject has one key, so one consumer handles its changes in order and no lock is needed.
 */
@Component
class ConfigChangedHandler(
    private val sync: ReadModelSync,
    private val permissions: PlayerPermissions,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun handle(event: ConfigChanged) {
        when (event.changeCase) {
            ChangeCase.GROUP -> {
                sync.group(event.group.id.toGroupId(), event.group.deleted)
            }

            ChangeCase.NETWORK_SETTINGS -> {
                sync.networkSettings()
            }

            ChangeCase.PERMISSION_GROUP -> {
                sync.permissionGroup(event.permissionGroup.id)
            }

            ChangeCase.PLAYER_RANK -> {
                permissions.publish(event.playerRank.playerUuid.toUuid("player_uuid"))
            }

            ChangeCase.NPC -> {
                sync.npc(event.npc.id, event.subjectId.toGroupId(), event.npc.deleted)
            }

            ChangeCase.PORTAL -> {
                sync.portals(event.subjectId.toGroupId())
            }

            ChangeCase.PUNISHMENT_TEMPLATE -> {
                sync.punishmentTemplates()
            }

            ChangeCase.CHAT_RULE -> {
                sync.chatRules()
            }

            // During an upgrade the other release may announce a change this one no longer has.
            ChangeCase.CHANGE_NOT_SET, null -> {
                log.info(
                    "Ignored a change of {} this release knows nothing of",
                    event.subjectId,
                )
            }
        }
    }
}
