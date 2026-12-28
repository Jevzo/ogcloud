package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.network.RoutingStrategy
import io.ogwars.cloud.domain.portal.Portal
import io.ogwars.cloud.domain.portal.PortalPlace
import io.ogwars.cloud.domain.portal.PortalTarget
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.NameTakenException
import io.ogwars.cloud.domain.store.PortalStore
import io.ogwars.cloud.domain.store.Revisioned
import io.ogwars.cloud.domain.store.StaleUpdateException
import io.ogwars.cloud.text.PortalKind
import io.ogwars.cloud.text.PortalShape
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.util.UUID

@PersistenceTest
class PortalStoreTest(
    @Autowired private val portals: PortalStore,
    @Autowired private val groups: GroupStore,
) {
    private val hub = GroupId("hub")
    private val round =
        PortalPlace(PortalKind.NETHER_Z, "world", -3, 64, 12, PortalShape(listOf(".##.", "####", ".##.")))
    private val gate = portal("gate", PortalTarget(GroupId("bedwars"), RoutingStrategy.MOST_FILLED))

    @BeforeEach
    fun hub() {
        groups.create(group(id = "hub"))
        groups.create(group(id = "arena"))
    }

    @Test
    fun `a portal keeps its shape and target through edits`() {
        val moved = gate.copy(name = "Gate", target = PortalTarget(GroupId("skywars"), null))

        portals.create(gate)
        portals.find(gate.id) shouldBe Revisioned(gate, 0)
        portals.update(expectedVersion = 0, moved)
        // An in-game create that Kafka delivers again undoes nothing.
        portals.create(gate)

        portals.findByGroup(hub) shouldContainExactly listOf(Revisioned(moved, 1))
        portals.findAll() shouldBe portals.findByGroup(hub)
        shouldThrow<StaleUpdateException> { portals.update(expectedVersion = 0, gate) }
        portals.delete(gate.id)
        portals.find(gate.id) shouldBe null
    }

    @Test
    fun `other groups' portals may have the same name`() {
        portals.create(gate)
        portals.create(gate.copy(id = UUID.randomUUID(), groupId = GroupId("arena")))

        portals.findAll().map { it.value.groupId.value } shouldContainExactly listOf("arena", "hub")
    }

    @Test
    fun `a new portal cannot take another one's name, whatever its case`() {
        portals.create(gate)

        shouldThrow<NameTakenException> { portals.create(portal("GATE", gate.target)) }
    }

    @Test
    fun `nor can a renamed one`() {
        val well = portal("well", gate.target)
        portals.create(gate)
        portals.create(well)

        shouldThrow<NameTakenException> { portals.update(expectedVersion = 0, well.copy(name = "gate")) }
    }

    private fun portal(
        name: String,
        target: PortalTarget,
    ) = Portal(UUID.randomUUID(), hub, name, round, target)
}
