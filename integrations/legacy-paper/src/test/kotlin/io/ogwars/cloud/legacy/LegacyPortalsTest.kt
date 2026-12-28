@file:Suppress("DEPRECATION") // 1.8 has no other way to a block's data than its numbers.

package io.ogwars.cloud.legacy

import io.ogwars.cloud.bukkit.BukkitLine
import io.ogwars.cloud.node.core.world.Position
import io.ogwars.cloud.portal.BlockKind
import io.ogwars.cloud.portal.BlockPosition
import io.ogwars.cloud.portal.PortalHub
import io.ogwars.cloud.portal.PortalSurface
import io.ogwars.cloud.text.PortalKind
import com.github.retrooper.packetevents.PacketEvents
import com.github.retrooper.packetevents.manager.server.ServerVersion
import com.github.retrooper.packetevents.protocol.player.User
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMultiBlockChange
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerPortalEvent
import org.junit.jupiter.api.Test

class LegacyPortalsTest {
    init {
        // A packet asks for the server's version as it is made.
        PacketEvents.setAPI(mockk(relaxed = true) { every { serverManager.version } returns ServerVersion.V_1_8_8 })
    }

    private val packets = mutableListOf<WrapperPlayServerMultiBlockChange>()
    private val user = mockk<User> { every { sendPacket(capture(packets)) } answers {} }
    private val world =
        mockk<World> {
            every { name } returns "world"
            every { isChunkLoaded(any<Int>(), any<Int>()) } answers { firstArg<Int>() < FAR }
            every { getBlockAt(any<Int>(), any<Int>(), any<Int>()) } answers {
                mockk {
                    every { type } returns if (thirdArg<Int>() == 0) Material.STONE else Material.PORTAL
                    every { data } returns 2
                }
            }
        }
    private val steve = mockk<Player> { every { this@mockk.world } returns this@LegacyPortalsTest.world }
    private val line = mockk<BukkitLine> { every { global(any()) } answers { firstArg<Runnable>().run() } }
    private val blocks = LegacyPortalBlocks(line) { user }

    private fun sent() =
        packets.map { packet -> packet.chunkPosition.x to packet.blocks.map { listOf(it.x, it.y, it.z, it.blockId) } }

    @Test
    fun `a portal goes out as numbers, one packet for each chunk`() {
        val across = setOf(BlockPosition(15, 70, 3), BlockPosition(16, 70, 3))
        blocks.draw(steve, PortalSurface(PortalKind.NETHER_X, "world", across))

        sent().shouldContainExactlyInAnyOrder(
            0 to listOf(listOf(15, 70, 3, 90 * 16 + 1)),
            1 to listOf(listOf(16, 70, 3, 90 * 16 + 1)),
        )
    }

    @Test
    fun `the world's own blocks come back with their data, but none that is not loaded`() {
        blocks.restore(steve, "elsewhere", setOf(BlockPosition(1, 70, 0)))
        blocks.restore(steve, "world", setOf(BlockPosition(1, 70, 0), BlockPosition(FAR * 16, 70, 0)))

        sent().shouldContainExactlyInAnyOrder(0 to listOf(listOf(1, 70, 0, 1 * 16 + 2)))
    }

    @Test
    fun `it knows a portal by its data`() {
        val look = blocks.look(world)

        look(BlockPosition(1, 70, 1)) shouldBe BlockKind.Portal(PortalKind.NETHER_Z)
        look(BlockPosition(1, 70, 0)) shouldBe BlockKind.Solid
        look(BlockPosition(FAR * 16, 70, 1)) shouldBe BlockKind.Solid
    }

    @Test
    fun `the way to the nether is closed only in OgCloud's portals`() {
        val hub =
            mockk<PortalHub<Player>> {
                every { touchedAt(any()) } answers
                    { firstArg<Position>().x < 5 }
            }

        fun cancelled(x: Double) =
            PlayerPortalEvent(steve, Location(world, x, 70.0, 0.0), null, null)
                .also(LegacyPortalEffects(hub)::onPlayer)
                .isCancelled

        cancelled(1.0) shouldBe true
        cancelled(9.0) shouldBe false
    }

    private companion object {
        /** From this chunk on, nothing is loaded. */
        const val FAR = 100
    }
}
