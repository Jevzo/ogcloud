package io.ogwars.cloud.controller.readmodel

import io.ogwars.cloud.contracts.KafkaKeys
import io.ogwars.cloud.contracts.events.v1.ChatRulesUpdated
import io.ogwars.cloud.contracts.events.v1.GroupUpdated
import io.ogwars.cloud.contracts.events.v1.NetworkSettingsUpdated
import io.ogwars.cloud.contracts.events.v1.NodeBroadcast
import io.ogwars.cloud.contracts.events.v1.NodeBroadcast.UpdateCase
import io.ogwars.cloud.contracts.events.v1.NpcUpdated
import io.ogwars.cloud.contracts.events.v1.PermissionGroupUpdated
import io.ogwars.cloud.contracts.events.v1.PlayerPermissionsUpdated
import io.ogwars.cloud.contracts.events.v1.PortalsUpdated
import io.ogwars.cloud.controller.CONTROLLER
import io.ogwars.cloud.messaging.EventMetadataFactory
import io.ogwars.cloud.messaging.EventPublisher
import io.ogwars.cloud.messaging.KafkaTopics
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/** `ogcloud.node.broadcast`: what the gateway fans out to nodes. Keyed by subject, so one subject's updates stay ordered. */
interface NodeBroadcasts {
    fun send(
        subjectId: String,
        update: NodeBroadcast.Builder.() -> Unit,
    )
}

/**
 * Sends each update until Kafka takes it, unless a newer one of the same subject and kind replaced it: the read models
 * already hold the change, so no resync would tell the nodes of one that got lost.
 */
@Component
class KafkaNodeBroadcasts internal constructor(
    private val publisher: EventPublisher,
    private val metadata: EventMetadataFactory,
    private val later: Executor,
) : NodeBroadcasts {
    private val log = LoggerFactory.getLogger(javaClass)
    private val sending = ConcurrentHashMap<Pair<String, UpdateCase>, NodeBroadcast>()

    @Autowired
    constructor(publisher: EventPublisher, metadata: EventMetadataFactory) : this(
        publisher,
        metadata,
        CompletableFuture.delayedExecutor(RETRY_SECONDS, TimeUnit.SECONDS, Thread::startVirtualThread),
    )

    override fun send(
        subjectId: String,
        update: NodeBroadcast.Builder.() -> Unit,
    ) {
        val broadcast =
            NodeBroadcast
                .newBuilder()
                .setMetadata(metadata.create(CONTROLLER))
                .setSubjectId(subjectId)
                .apply(update)
                .build()
        sending[broadcast.key()] = broadcast
        publish(broadcast)
    }

    private fun publish(broadcast: NodeBroadcast) {
        publisher.publish(KafkaTopics.NODE_BROADCAST, broadcast.subjectId, broadcast).whenComplete { _, error ->
            if (error == null) {
                sending.remove(broadcast.key(), broadcast)
            } else {
                log.warn("The {} update of {} is sent again", broadcast.updateCase, broadcast.subjectId)
                later.execute { if (sending[broadcast.key()] == broadcast) publish(broadcast) }
            }
        }
    }

    private fun NodeBroadcast.key() = subjectId to updateCase

    private companion object {
        const val RETRY_SECONDS = 5L
    }
}

fun NodeBroadcasts.network(settings: NetworkSettingsUpdated) =
    send(KafkaKeys.NETWORK_SUBJECT) {
        setNetworkSettings(settings)
    }

fun NodeBroadcasts.group(group: GroupUpdated) = send(group.groupId) { setGroup(group) }

fun NodeBroadcasts.permissionGroup(
    id: String,
    version: Long,
    deleted: Boolean,
) = send(id) {
    setPermissionGroup(
        PermissionGroupUpdated
            .newBuilder()
            .setPermissionGroupId(id)
            .setVersion(version)
            .setDeleted(deleted),
    )
}

fun NodeBroadcasts.playerPermissions(
    playerUuid: String,
    permissionGroupId: String,
    version: Long,
) = send(playerUuid) {
    setPlayerPermissions(
        PlayerPermissionsUpdated
            .newBuilder()
            .setPlayerUuid(
                playerUuid,
            ).setPermissionGroupId(permissionGroupId)
            .setVersion(version),
    )
}

/** NPC lists are reloaded per group on this signal; NPCs have no row version of their own. */
fun NodeBroadcasts.npc(
    npcId: String,
    groupId: String,
    deleted: Boolean,
) = send(groupId) {
    setNpc(
        NpcUpdated
            .newBuilder()
            .setNpcId(npcId)
            .setGroupId(groupId)
            .setDeleted(deleted),
    )
}

/** The group's servers load all their portals again (D-0361). */
fun NodeBroadcasts.portals(groupId: String) =
    send(groupId) { setPortals(PortalsUpdated.newBuilder().setGroupId(groupId)) }

/** Every backend loads the chat rules again (D-0366). */
fun NodeBroadcasts.chatRules() = send(KafkaKeys.NETWORK_SUBJECT) { setChatRules(ChatRulesUpdated.getDefaultInstance()) }
