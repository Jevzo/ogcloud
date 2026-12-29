package io.ogwars.cloud.bukkit

import io.ogwars.cloud.node.core.world.Position
import io.ogwars.cloud.npc.NpcHub
import io.ogwars.cloud.portal.PortalHub
import io.ogwars.cloud.portal.PortalViewer
import io.ogwars.cloud.portal.PortalWands
import com.github.retrooper.packetevents.protocol.player.User
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import io.mockk.verify
import net.kyori.adventure.text.Component
import org.bukkit.Location
import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerMoveEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerRespawnEvent
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit

class PlayerTrackerTest {
    private val server = MockBukkit.mock()
    private val steve = server.addPlayer("Steve")
    private val world = steve.world
    private val hub = mockk<NpcHub<User>>(relaxed = true)
    private val portals = mockk<PortalHub<Player>>(relaxed = true)
    private val wands = mockk<PortalWands<Player>>(relaxed = true)
    private val user = mockk<User>()
    private val line = InlineLine()
    private val tracker =
        PlayerTracker(
            line,
            listOf(NpcFollower(hub) { if (it == steve) user else null }, PortalFollower(portals, wands)),
        )

    @AfterEach
    fun unmock() = MockBukkit.unmock()

    @Test
    fun `moves tell the hubs where a known player stands, and quits remove them`() {
        val to = Location(world, 3.0, 64.0, 4.0, 90f, 0f)

        tracker.onMove(PlayerMoveEvent(steve, steve.location, to))
        tracker.onQuit(PlayerQuitEvent(steve, Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED))

        verify {
            hub.moved(
                match {
                    it.uuid == steve.uniqueId &&
                        it.location == Position(world.name, 3.0, 64.0, 4.0, 90f, 0f) &&
                        it.connection == user
                },
            )
            hub.left(steve.uniqueId)
            portals.moved(
                PortalViewer(steve.uniqueId, Position(world.name, 3.0, 64.0, 4.0, 90f, 0f), steve.isOnGround, steve),
            )
            wands.left(steve.uniqueId)
            portals.left(steve.uniqueId)
        }
    }

    @Test
    fun `a respawn is no walk to the portals`() {
        val at = Location(world, 1.0, 64.0, 2.0)

        tracker.onRespawn(PlayerRespawnEvent(steve, at, false, false, false, PlayerRespawnEvent.RespawnReason.DEATH))

        verify { portals.respawned(match { it.uuid == steve.uniqueId && it.location == at.toPosition() }) }
        verify(exactly = 0) { portals.moved(any()) }
        verify { hub.moved(match { it.location == at.toPosition() }) }
    }

    @Test
    fun `a player without a connection sees no NPCs yet, but portals`() {
        val alex = server.addPlayer("Alex")

        tracker.onMove(PlayerMoveEvent(alex, alex.location, alex.location))

        verify(exactly = 0) { hub.moved(any()) }
        verify { portals.moved(match { it.uuid == alex.uniqueId }) }
    }

    @Test
    fun `a teleport tells the hubs at once, as Bukkit reports none as a move, and is no walk`() {
        server.pluginManager.registerEvents(tracker, MockBukkit.createMockPlugin())

        steve.teleport(Location(world, 200.0, 80.0, -7.0, 0f, 0f))

        val there = Position(world.name, 200.0, 80.0, -7.0, 0f, 0f)
        verify { hub.moved(match { it.location == there }) }
        verify { portals.teleported(match { it.location == there }) }
        verify(exactly = 0) { portals.moved(any()) }
    }

    @Test
    fun `a watched player who came somewhere without an event is told to the hub once`() {
        tracker.start()
        tracker.onMove(PlayerMoveEvent(steve, steve.location, steve.location))

        // The tracker listens to nothing here, as no server reports the moves of someone who rides.
        steve.teleport(Location(world, 200.0, 80.0, -7.0, 0f, 0f))
        repeat(2) { line.watch(steve) }

        verify(exactly = 1) { hub.moved(match { it.location == Position(world.name, 200.0, 80.0, -7.0, 0f, 0f) }) }
        verify(exactly = 2) { hub.moved(any()) }
    }

    @Test
    fun `admins are placed and moved through the line`() {
        val places = BukkitPlaces(server, line)

        places.teleport(steve.uniqueId, Position(world.name, 10.0, 70.0, -2.0, 45f, 10f))

        places.position(steve.uniqueId) shouldBe Position(world.name, 10.0, 70.0, -2.0, 45f, 10f)
    }
}
