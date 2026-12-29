package io.ogwars.cloud.api.ingame

import io.ogwars.cloud.api.npcs.NPCS_PATH
import io.ogwars.cloud.apitest.ApiTest
import io.ogwars.cloud.contracts.internal.v1.NpcChangeRequested
import io.ogwars.cloud.contracts.node.v1.NpcPatch
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.audit.ActorType
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.npc.Location
import io.ogwars.cloud.domain.npc.Npc
import io.ogwars.cloud.domain.npc.NpcAction
import io.ogwars.cloud.domain.privacy.Person
import io.ogwars.cloud.domain.store.AuditLogStore
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.NpcStore
import io.ogwars.cloud.livestate.toProto
import io.ogwars.cloud.messaging.EventMetadataFactory
import io.ogwars.cloud.messaging.EventPublisher
import io.ogwars.cloud.messaging.KafkaTopics
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

/** NPC edits from in-game admins (D-0129). */
@ApiTest
class InGameNpcEditsTest(
    @Autowired private val groups: GroupStore,
    @Autowired private val npcs: NpcStore,
    @Autowired private val audit: AuditLogStore,
    @Autowired private val publisher: EventPublisher,
    @Autowired private val metadata: EventMetadataFactory,
) {
    private val admin = UUID.randomUUID()
    private val hub = newGroup()
    private val arena = newGroup()

    @Test
    fun `an in-game admin's edits land like dashboard edits, audited as the player`() {
        val id = UUID.randomUUID()

        publish(hub, id) { setCreate(npc(id, hub, "Shop").toBuilder().setSubtitle("Open")) }
        runBlocking { eventually(WAIT) { npcs.find(id)?.value?.title shouldBe "Shop" } }
        publish(hub, id) { setUpdate(patch(id, "Shop 2")) }
        // A patch changes only what it names (D-0140).
        runBlocking {
            eventually(
                WAIT,
            ) { npcs.find(id)?.value?.let { it.title to it.subtitle } shouldBe ("Shop 2" to "Open") }
        }
        publish(hub, id) { setDeleteNpcId(id.toString()) }
        runBlocking {
            eventually(WAIT) {
                npcs.find(id) shouldBe null
                // Audited right after each change, so wait for the entries too.
                audit.about(Person(admin.toString())).map { it.action to it.metadata } shouldContainExactlyInAnyOrder
                    listOf(
                        "POST $NPCS_PATH" to emptyMap(),
                        "PUT $NPCS_PATH/{id}" to mapOf("title" to "Shop → Shop 2"),
                        "DELETE $NPCS_PATH/{id}" to emptyMap(),
                    )
            }
        }
    }

    @Test
    fun `an NPC whose click leads to a group that is gone can still be edited`() {
        val gone = newGroup()
        val id = UUID.randomUUID()
        val click = NpcAction.Transfer(GroupId(gone), null)
        npcs.create(Npc(id, GroupId(hub), Location("world", 0.5, 64.0, 0.5), "Shop", rightClick = click))
        groups.softDelete(GroupId(gone), Instant.now())

        publish(hub, id) { setUpdate(patch(id, "Closed")) }

        runBlocking { eventually(WAIT) { npcs.find(id)?.value?.title shouldBe "Closed" } }
        npcs.find(id)?.value?.rightClick shouldBe click
    }

    @Test
    fun `a server edits only its own group's NPCs`() {
        val id = UUID.randomUUID()

        publish(hub, id) { setCreate(npc(id, hub, "Shop")) }
        publish(arena, id) { setUpdate(patch(id, "Taken")) }
        publish(arena, id) { setDeleteNpcId(id.toString()) }
        // Same key, same partition: once this edit shows, the refused ones were handled before it.
        publish(hub, id) { setUpdate(patch(id, "Last")) }

        runBlocking { eventually(WAIT) { npcs.find(id)?.value?.title shouldBe "Last" } }
        npcs.find(id)?.value?.groupId shouldBe GroupId(hub)
    }

    private fun publish(
        group: String,
        id: UUID,
        change: NpcChangeRequested.Builder.() -> Unit,
    ) = publisher.publishAndWait(
        KafkaTopics.NPC_CHANGE,
        id.toString(),
        NpcChangeRequested
            .newBuilder()
            .setMetadata(metadata.create(Actor(ActorType.PLAYER, admin.toString())))
            .setGroupId(group)
            .apply(change)
            .build(),
    )

    private fun npc(
        id: UUID,
        group: String,
        title: String,
    ) = Npc(id, GroupId(group), Location("world", 0.5, 64.0, 0.5), title).toProto()

    private fun patch(
        id: UUID,
        title: String,
    ) = NpcPatch
        .newBuilder()
        .setNpcId(id.toString())
        .setTitle(title)

    private fun newGroup(): String {
        val id = "npc-${UUID.randomUUID().toString().take(SUFFIX)}"
        groups.create(group(id = id))
        return id
    }

    private companion object {
        const val SUFFIX = 8
        val WAIT = 30.seconds
    }
}
