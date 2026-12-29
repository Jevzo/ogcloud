package io.ogwars.cloud.paper

import io.ogwars.cloud.portal.BlockKind
import io.ogwars.cloud.portal.BlockPosition
import io.ogwars.cloud.portal.PortalHub
import io.ogwars.cloud.portal.PortalSurface
import io.ogwars.cloud.text.PortalKind
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.papermc.paper.event.entity.EntityInsideBlockEvent
import io.papermc.paper.math.Position
import org.bukkit.Axis
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.data.BlockData
import org.bukkit.block.data.Orientable
import org.bukkit.entity.Player
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit

class PaperPortalsTest {
    private val server = MockBukkit.mock()
    private val world: World = server.addSimpleWorld("world")
    private val blocks = PaperPortalBlocks(MockBukkit.createMockPlugin())
    private val seen = slot<Map<Position, BlockData>>()
    private val steve =
        mockk<Player> {
            every { sendMultiBlockChange(capture(seen)) } answers {}
            every { this@mockk.world } returns this@PaperPortalsTest.world
        }
    private val first = BlockPosition(1, 65, 1)
    private val second = BlockPosition(2, 65, 1)

    @AfterEach
    fun unmock() = MockBukkit.unmock()

    @Test
    fun `a portal goes out in one packet, along its own axis`() {
        blocks.draw(steve, PortalSurface(PortalKind.NETHER_Z, "world", setOf(first)))
        seen.captured.values
            .single()
            .let { it as Orientable }
            .axis shouldBe Axis.Z

        blocks.draw(steve, PortalSurface(PortalKind.END, "world", setOf(first, second)))
        seen.captured.keys
            .map { it.blockX() }
            .shouldContainExactlyInAnyOrder(1, 2)
        seen.captured.values
            .map { it.material }
            .toSet() shouldBe setOf(Material.END_PORTAL)
    }

    @Test
    fun `what the world has there comes back, but in no other world`() {
        world.getBlockAt(1, 65, 1).type = Material.GOLD_BLOCK
        world.loadChunk(0, 0)

        blocks.restore(steve, "nowhere", setOf(first))
        blocks.restore(steve, "world", setOf(first, second))
        server.scheduler.performOneTick()

        seen.captured.values
            .map { it.material }
            .shouldContainExactlyInAnyOrder(Material.GOLD_BLOCK, Material.AIR)
    }

    @Test
    fun `it tells open space, solid blocks and portals apart, and takes unloaded chunks for solid`() {
        fun block(
            type: Material,
            passable: Boolean,
        ) = mockk<Block> {
            every { this@mockk.type } returns type
            // MockBukkit does not know this of a block.
            every { isPassable } returns passable
        }
        val look =
            blocks.look(
                mockk {
                    every { isChunkLoaded(any(), any()) } answers { firstArg<Int>() == 0 }
                    every { getBlockAt(1, 65, 1) } returns block(Material.STONE, passable = false)
                    every { getBlockAt(2, 65, 1) } returns block(Material.SHORT_GRASS, passable = true)
                    every { getBlockAt(3, 65, 1) } returns block(Material.END_PORTAL, passable = true)
                },
            )

        look(first) shouldBe BlockKind.Solid
        look(second) shouldBe BlockKind.Open
        look(BlockPosition(3, 65, 1)) shouldBe BlockKind.Portal(PortalKind.END)
        look(BlockPosition(5_000, 65, 1)) shouldBe BlockKind.Solid
    }

    @Test
    fun `Minecraft's own portals do nothing where OgCloud's stand, and work everywhere else`() {
        val hub =
            mockk<PortalHub<Player>> {
                every { fills("world", any()) } answers
                    { secondArg<BlockPosition>() == first }
            }

        fun inside(
            at: BlockPosition,
            type: Material,
        ): Boolean {
            val block = world.getBlockAt(at.x, at.y, at.z).also { it.type = type }
            return EntityInsideBlockEvent(server.addPlayer(), block).also(PortalEffects(hub)::onInside).isCancelled
        }

        inside(first, Material.NETHER_PORTAL) shouldBe true
        inside(second, Material.NETHER_PORTAL) shouldBe false
        inside(first, Material.COBWEB) shouldBe false
    }
}
