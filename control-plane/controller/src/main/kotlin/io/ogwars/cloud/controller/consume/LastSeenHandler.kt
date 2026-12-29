package io.ogwars.cloud.controller.consume

import io.ogwars.cloud.contracts.events.v1.PlayerActivity
import io.ogwars.cloud.contracts.toInstant
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.messaging.toUuid
import org.springframework.stereotype.Component

/**
 * `ogcloud.player.activity`: notes when players leave, since whoever was here lately can be reported (D-0363). It reads the
 * topic on its own, so sessions stay right while PostgreSQL is away.
 */
@Component
class LastSeenHandler(
    private val players: PlayerStore,
) {
    fun handle(activity: PlayerActivity) {
        if (!activity.hasDisconnected()) return
        players.recordLeft(activity.playerUuid.toUuid("player_uuid"), activity.metadata.occurredAt.toInstant())
    }
}
