package io.ogwars.cloud.vanilla

import io.ogwars.cloud.npc.NpcHub
import io.ogwars.cloud.portal.PortalHub
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.level.Level
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.util.UUID

class VanillaTrackerTest {
    private val steve = UUID.randomUUID()
    private var at = 0.0
    private val player =
        mockk<ServerPlayer>(relaxed = true) {
            every { uuid } returns steve
            every { x } answers { at }
            every { level() } returns mockk { every { dimension() } returns Level.OVERWORLD }
        }
    private val npcs = mockk<NpcHub<ServerPlayer>>(relaxed = true)
    private val portals = mockk<PortalHub<ServerPlayer>>(relaxed = true)
    private val players = OnlinePlayers().apply { joined(player) }
    private val tracker = VanillaTracker(players, npcs, portals, mockk(relaxed = true))

    @Test
    fun `a teleport is no walk, but the next step is one again`() {
        tracker.joined(player)
        at = 5.0
        tracker.teleported(player)
        tracker.tick()
        at = 5.2
        tracker.tick()

        verifyOrder {
            portals.moved(match { it.location.x == 0.0 })
            portals.teleported(match { it.location.x == 5.0 })
            portals.moved(match { it.location.x == 5.2 })
        }
    }

    @Test
    fun `whom the server only holds back where they are was not put elsewhere`() {
        tracker.joined(player)
        tracker.teleported(player)
        tracker.tick()
        at = 0.2
        tracker.tick()

        verify(exactly = 0) { portals.teleported(any()) }
        verify { portals.moved(match { it.location.x == 0.2 }) }
    }

    private companion object {
        @JvmStatic
        @BeforeAll
        fun minecraft() {
            SharedConstants.tryDetectVersion()
            Bootstrap.bootStrap()
        }
    }
}
