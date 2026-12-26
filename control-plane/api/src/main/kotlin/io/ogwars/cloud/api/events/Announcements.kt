package io.ogwars.cloud.api.events

import io.ogwars.cloud.contracts.KafkaKeys
import io.ogwars.cloud.contracts.events.v1.ConfigChanged
import io.ogwars.cloud.contracts.events.v1.DefaultPermissionGroupChanged
import io.ogwars.cloud.contracts.events.v1.EntityChanged
import io.ogwars.cloud.contracts.events.v1.JobRequested
import io.ogwars.cloud.contracts.events.v1.PlayerRankChanged
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.permission.PlayerRank
import io.ogwars.cloud.messaging.EventMetadataFactory
import io.ogwars.cloud.messaging.EventPublisher
import io.ogwars.cloud.messaging.KafkaTopics
import com.google.protobuf.Message
import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Tells the controller about changes already committed to PostgreSQL. A lost announcement is logged, not surfaced, and
 * nobody waits for Kafka longer than [PATIENCE]: the change is saved, and the controller's resync and job polling catch
 * up (D-0039, D-0100).
 */
@Component
class Announcements(
    private val publisher: EventPublisher,
    private val metadata: EventMetadataFactory,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // One thread, so announcements leave in the order they were made; sending may block while Kafka is away.
    private val sender = Executors.newSingleThreadExecutor(Thread.ofVirtual().name("announcements").factory())

    @PreDestroy
    fun stop() = sender.shutdown()

    fun group(
        actor: Actor,
        id: GroupId,
        deleted: Boolean = false,
    ) = configChanged(actor, id.value) { setGroup(entity(id.value, deleted)) }

    fun permissionGroup(
        actor: Actor,
        id: String,
        deleted: Boolean = false,
    ) = configChanged(actor, id) { setPermissionGroup(entity(id, deleted)) }

    fun defaultPermissionGroup(
        actor: Actor,
        id: String,
    ) = configChanged(actor, id) {
        setDefaultPermissionGroup(DefaultPermissionGroupChanged.newBuilder().setPermissionGroupId(id))
    }

    fun playerRanks(
        actor: Actor,
        ranks: List<PlayerRank>,
    ) = publish(
        ranks.map { rank ->
            configChange(actor, rank.playerUuid.toString()) {
                setPlayerRank(
                    PlayerRankChanged
                        .newBuilder()
                        .setPlayerUuid(rank.playerUuid.toString())
                        .setPermissionGroupId(rank.groupId),
                )
            }
        },
    )

    /** NPC changes are keyed by group, so each group's servers see them in order. */
    fun npc(
        actor: Actor,
        groupId: GroupId,
        npcId: UUID,
        deleted: Boolean = false,
    ) = configChanged(actor, groupId.value) { setNpc(entity(npcId.toString(), deleted)) }

    fun networkSettings(actor: Actor) =
        configChanged(actor, KafkaKeys.NETWORK_SUBJECT) {
            setNetworkSettings(entity(KafkaKeys.NETWORK_SUBJECT))
        }

    fun job(
        actor: Actor,
        jobId: UUID,
    ) = publish(
        listOf(
            Announcement(
                KafkaTopics.JOB_REQUESTED,
                jobId.toString(),
                JobRequested
                    .newBuilder()
                    .setMetadata(metadata.create(actor))
                    .setJobId(jobId.toString())
                    .build(),
            ),
        ),
    )

    private fun configChanged(
        actor: Actor,
        subjectId: String,
        change: ConfigChanged.Builder.() -> Unit,
    ) = publish(listOf(configChange(actor, subjectId, change)))

    private fun configChange(
        actor: Actor,
        subjectId: String,
        change: ConfigChanged.Builder.() -> Unit,
    ) = Announcement(
        KafkaTopics.CONFIG_CHANGED,
        subjectId,
        ConfigChanged
            .newBuilder()
            .setMetadata(metadata.create(actor))
            .setSubjectId(subjectId)
            .apply(change)
            .build(),
    )

    private fun entity(
        id: String,
        deleted: Boolean = false,
    ) = EntityChanged
        .newBuilder()
        .setId(id)
        .setDeleted(deleted)
        .build()

    /** The publisher logs each record that fails; here it only matters that somebody waits for the answer. */
    private fun publish(announcements: List<Announcement>) {
        val sent =
            announcements.map { (topic, key, event) ->
                CompletableFuture.supplyAsync({ publisher.publish(topic, key, event) }, sender).thenCompose { it }
            }
        try {
            CompletableFuture.allOf(*sent.toTypedArray()).get(PATIENCE.toMillis(), TimeUnit.MILLISECONDS)
        } catch (e: ExecutionException) {
            log.error("Announcing a change failed; the controller's resync will pick it up", e)
        } catch (_: TimeoutException) {
            log.warn("Kafka has not taken an announcement within {}; the caller goes on without waiting", PATIENCE)
        }
    }

    private data class Announcement(
        val topic: String,
        val key: String,
        val event: Message,
    )

    companion object {
        internal val PATIENCE: Duration = Duration.ofSeconds(2)
    }
}
