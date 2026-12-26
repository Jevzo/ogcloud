package io.ogwars.cloud.api.link

import io.ogwars.cloud.contracts.events.v1.PlayerActivity
import io.ogwars.cloud.contracts.isPlayerName
import io.ogwars.cloud.messaging.KafkaComponents
import io.ogwars.cloud.messaging.KafkaTopics
import io.ogwars.cloud.messaging.ListenerContainers
import io.ogwars.cloud.messaging.NonRetryableEventException
import io.ogwars.cloud.messaging.protobufContainer
import io.ogwars.cloud.messaging.toUuid
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.stereotype.Component

/** Reads player connects so linked usernames follow Minecraft name changes (D-0106); API replicas share the partitions. */
@Component
class UsernameSync(
    components: KafkaComponents,
    template: KafkaTemplate<String, ByteArray>,
    private val links: MinecraftLinks,
) : ListenerContainers() {
    override val containers =
        listOf(
            components
                .listenerContainerFactory(GROUP, template)
                .protobufContainer(KafkaTopics.PLAYER_ACTIVITY, PlayerActivity.parser(), ::handle),
        )

    private fun handle(activity: PlayerActivity) {
        if (!activity.hasConnected()) return
        val name = activity.connected.playerName
        if (!isPlayerName(name)) throw NonRetryableEventException("No player is called '$name'")
        links.syncUsername(activity.playerUuid.toUuid("player_uuid"), name)
    }

    private companion object {
        const val GROUP = "ogcloud-api-username-sync"
    }
}
