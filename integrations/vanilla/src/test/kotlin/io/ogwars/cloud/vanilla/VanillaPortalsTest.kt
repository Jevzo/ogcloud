package io.ogwars.cloud.vanilla

import io.ogwars.cloud.portal.BlockKind
import io.ogwars.cloud.portal.BlockPosition
import io.ogwars.cloud.text.PortalKind
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import net.minecraft.SharedConstants
import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.core.SectionPos
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket
import net.minecraft.server.Bootstrap
import net.minecraft.world.level.biome.Biome
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunkSection
import net.minecraft.world.level.chunk.PalettedContainer
import net.minecraft.world.level.chunk.PalettedContainerRO
import net.minecraft.world.level.chunk.Strategy
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

class VanillaPortalsTest {
    private fun section(state: BlockState) =
        LevelChunkSection(
            PalettedContainer(state, Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY)),
            mockk<PalettedContainerRO<Holder<Biome>>>(),
        )

    private fun List<ClientboundSectionBlocksUpdatePacket>.changes(): List<Pair<BlockPos, BlockState>> =
        buildList { this@changes.forEach { it.runUpdates { at, state -> add(at.immutable() to state) } } }

    @Test
    fun `blocks go out in one packet for each section, below zero too`() {
        val portal = PortalKind.NETHER_Z.toMinecraft()
        val blocks = setOf(BlockPosition(-1, 63, 5), BlockPosition(-1, 64, 5), BlockPosition(-2, 64, 5))

        val packets = updates(blocks) { section(portal) }

        packets shouldHaveSize 2
        packets.changes().shouldContainExactlyInAnyOrder(blocks.map { BlockPos(it.x, it.y, it.z) to portal })
    }

    @Test
    fun `a section the world does not have is left out`() {
        updates(setOf(BlockPosition(0, 5_000, 0))) { null }.shouldBeEmpty()

        val stone = section(Blocks.STONE.defaultBlockState())
        updates(setOf(BlockPosition(0, 5_000, 0), BlockPosition(3, 2, 1))) {
            stone.takeIf { _ ->
                it ==
                    SectionPos.of(0, 0, 0)
            }
        }.changes()
            .shouldContainExactlyInAnyOrder(BlockPos(3, 2, 1) to Blocks.STONE.defaultBlockState())
    }

    @Test
    fun `it knows Minecraft's portals by their axis`() {
        PortalKind.entries.forEach { it.toMinecraft().portalKind() shouldBe BlockKind.Portal(it) }
        Blocks.OBSIDIAN
            .defaultBlockState()
            .portalKind()
            .shouldBeNull()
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
