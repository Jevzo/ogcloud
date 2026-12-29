package io.ogwars.cloud.api.portals

import io.ogwars.cloud.api.ingame.InGamePortalEdits
import io.ogwars.cloud.apitest.ApiTest
import io.ogwars.cloud.apitest.KafkaProbe
import io.ogwars.cloud.apitest.OAuthHttp
import io.ogwars.cloud.apitest.TestUsers
import io.ogwars.cloud.contracts.events.v1.ConfigChanged
import io.ogwars.cloud.contracts.internal.v1.PortalChangeRequested
import io.ogwars.cloud.contracts.node.v1.PortalPatch
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.audit.ActorType
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.portal.Portal
import io.ogwars.cloud.domain.portal.PortalPlace
import io.ogwars.cloud.domain.portal.PortalTarget
import io.ogwars.cloud.domain.privacy.Person
import io.ogwars.cloud.domain.store.AuditLogStore
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.PortalStore
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.domain.user.BuiltInRole
import io.ogwars.cloud.livestate.toProto
import io.ogwars.cloud.messaging.EventMetadataFactory
import io.ogwars.cloud.messaging.EventPublisher
import io.ogwars.cloud.messaging.KafkaTopics
import io.ogwars.cloud.text.PortalKind
import io.ogwars.cloud.text.PortalShape
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.security.crypto.password.PasswordEncoder
import java.time.Instant
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

/** Portals: made and shaped in game, edited there and through the API (D-0361). */
@ApiTest
class PortalsTest(
    @LocalServerPort port: Int,
    @Autowired users: WebUserStore,
    @Autowired passwords: PasswordEncoder,
    @Autowired private val groups: GroupStore,
    @Autowired private val portals: PortalStore,
    @Autowired private val audit: AuditLogStore,
    @Autowired private val publisher: EventPublisher,
    @Autowired private val metadata: EventMetadataFactory,
    @Autowired private val inGame: InGamePortalEdits,
    @Value("\${ogcloud.kafka.bootstrap-servers}") kafka: String,
) {
    private val oauth = OAuthHttp(port)
    private val probe = KafkaProbe(kafka)
    private val admin = TestUsers(users, passwords).let { it.token(it.create(BuiltInRole.ADMIN.id)) }
    private val player = UUID.randomUUID()
    private val hub = newGroup()
    private val arena = newGroup()
    private val place = PortalPlace(PortalKind.NETHER_X, "world", 0, 64, 5, PortalShape(listOf(".#.", "###")))

    @Test
    fun `the dashboard renames, retargets and deletes a portal, whose place stays`() {
        val gate = portal(hub, "gate").also(portals::create)
        val listed = oauth.jsonList(oauth.call("GET", "$PORTALS_PATH?groupId=$hub", admin)).single() as Map<*, *>
        listed["place"] shouldBe
            mapOf("kind" to "NETHER_X", "world" to "world", "x" to 0, "y" to 64, "z" to 5, "rows" to place.shape.rows)

        val change = change("Arena", target = hub, version = listed["version"])
        oauth.call("PUT", "$PORTALS_PATH/${gate.id}", admin, change).statusCode() shouldBe OK
        // Somebody saved meanwhile, so the version read is stale (D-0069).
        oauth.call("PUT", "$PORTALS_PATH/${gate.id}", admin, change).statusCode() shouldBe CONFLICT
        portals.find(gate.id)?.value shouldBe gate.copy(name = "Arena", target = PortalTarget(GroupId(hub), null))
        probe.received(KafkaTopics.CONFIG_CHANGED) {
            ConfigChanged.parseFrom(it).let { c -> c.subjectId == hub && c.portal.id == gate.id.toString() }
        } shouldBe true

        oauth.call("DELETE", "$PORTALS_PATH/${gate.id}", admin).statusCode() shouldBe NO_CONTENT
        oauth.call("GET", "$PORTALS_PATH/${gate.id}", admin).statusCode() shouldBe NOT_FOUND
    }

    @Test
    fun `a name twice in a group and a target nobody can stand in are refused`() {
        val gate = portal(hub, "gate").also(portals::create)
        portals.create(portal(hub, "well"))
        val path = "$PORTALS_PATH/${gate.id}"

        oauth.call("PUT", path, admin, change("WELL", target = arena, version = 0)).statusCode() shouldBe CONFLICT
        listOf(
            change("the gate", target = arena, version = 0),
            change("gate", target = "no-such-group", version = 0),
            change("gate", target = newGroup(GroupType.PROXY), version = 0),
        ).forEach { oauth.call("PUT", path, admin, it).statusCode() shouldBe BAD_REQUEST }
    }

    @Test
    fun `a portal whose target group is gone can still be renamed and drawn anew, but not lead there again`() {
        val gone = newGroup()
        val gate = portal(hub, "gate").copy(target = PortalTarget(GroupId(gone), null)).also(portals::create)
        val other = portal(hub, "other").also(portals::create)
        groups.softDelete(GroupId(gone), Instant.now())

        put(gate, change("door", target = gone, version = 0)) shouldBe OK
        put(other, change("other", target = gone, version = 0)) shouldBe BAD_REQUEST
        val higher = place.copy(y = 70)
        inGame.handle(requested(hub) { setUpdate(patch(gate.id).setPlace(gate.copy(place = higher).toProto().place)) })

        portals.find(gate.id)?.value shouldBe gate.copy(name = "door", place = higher)
    }

    @Test
    fun `of two admins who take a name in the same moment, the later one's portal is left out`() {
        portals.create(portal(hub, "gate"))
        val second = portal(hub, "GATE")
        val third = portal(hub, "well").also(portals::create)

        inGame.handle(requested(hub) { setCreate(second.toProto()) })
        inGame.handle(requested(hub) { setUpdate(patch(third.id).setName("Gate")) })

        portals.find(second.id) shouldBe null
        portals.find(third.id)?.value shouldBe third
        audit.about(Person(player.toString())).shouldBeEmpty()
    }

    @Test
    fun `an in-game admin's edits land like the dashboard's, audited as the player`() {
        val gate = portal(hub, "gate")
        val wider = place.copy(shape = PortalShape(listOf("###", "###")))

        publish(hub, gate.id) { setCreate(gate.toProto()) }
        publish(hub, gate.id) { setUpdate(patch(gate.id).setName("well")) }
        publish(hub, gate.id) { setUpdate(patch(gate.id).setPlace(gate.copy(place = wider).toProto().place)) }
        soon { portals.find(gate.id)?.value shouldBe gate.copy(name = "well", place = wider) }
        publish(hub, gate.id) { setDeletePortalId(gate.id.toString()) }

        soon {
            portals.find(gate.id) shouldBe null
            // Audited right after each change, so wait for the entries too.
            audit.about(Person(player.toString())).map { it.action to it.metadata } shouldContainExactlyInAnyOrder
                listOf(
                    "POST $PORTALS_PATH" to emptyMap(),
                    "PUT $PORTALS_PATH/{id}" to mapOf("name" to "gate → well"),
                    "PUT $PORTALS_PATH/{id}" to mapOf("shape" to "changed"),
                    "DELETE $PORTALS_PATH/{id}" to emptyMap(),
                )
        }
    }

    @Test
    fun `a server edits only its own group's portals`() {
        val gate = portal(hub, "gate").also(portals::create)

        publish(arena, gate.id) { setUpdate(patch(gate.id).setName("taken")) }
        publish(arena, gate.id) { setDeletePortalId(gate.id.toString()) }
        // Same key, same partition: once this edit shows, the refused ones were handled before it.
        publish(hub, gate.id) { setUpdate(patch(gate.id).setName("last")) }

        soon { portals.find(gate.id)?.value?.name shouldBe "last" }
        portals.find(gate.id)?.revision shouldBe 1
    }

    private fun put(
        portal: Portal,
        change: Any,
    ) = oauth.call("PUT", "$PORTALS_PATH/${portal.id}", admin, change).statusCode()

    private fun soon(holds: suspend () -> Unit) = runBlocking { eventually(WAIT) { holds() } }

    private fun portal(
        group: String,
        name: String,
    ) = Portal(UUID.randomUUID(), GroupId(group), name, place, PortalTarget(GroupId(arena), null))

    private fun change(
        name: String,
        target: String,
        version: Any?,
    ) = mapOf(
        "settings" to mapOf("name" to name, "targetGroupId" to target, "routingStrategy" to null),
        "version" to version,
    )

    private fun patch(id: UUID) = PortalPatch.newBuilder().setPortalId(id.toString())

    private fun publish(
        group: String,
        id: UUID,
        change: PortalChangeRequested.Builder.() -> Unit,
    ) = publisher.publishAndWait(KafkaTopics.PORTAL_CHANGE, id.toString(), requested(group, change))

    private fun requested(
        group: String,
        change: PortalChangeRequested.Builder.() -> Unit,
    ) = PortalChangeRequested
        .newBuilder()
        .setMetadata(metadata.create(Actor(ActorType.PLAYER, player.toString())))
        .setGroupId(group)
        .apply(change)
        .build()

    private fun newGroup(type: GroupType = GroupType.DYNAMIC): String {
        val id = "portal-${UUID.randomUUID().toString().take(SUFFIX)}"
        groups.create(group(id = id, type = type))
        return id
    }

    private companion object {
        const val SUFFIX = 8
        const val OK = 200
        const val NO_CONTENT = 204
        const val BAD_REQUEST = 400
        const val NOT_FOUND = 404
        const val CONFLICT = 409
        val WAIT = 30.seconds
    }
}
