package io.ogwars.cloud.vanilla

import io.ogwars.cloud.node.core.command.prefixed
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.world.Position
import io.ogwars.cloud.portal.BlockKind
import io.ogwars.cloud.portal.BlockLook
import io.ogwars.cloud.portal.BlockPosition
import io.ogwars.cloud.portal.PortalBlocks
import io.ogwars.cloud.portal.PortalHub
import io.ogwars.cloud.portal.PortalSurface
import io.ogwars.cloud.portal.PortalWands
import io.ogwars.cloud.portal.reply
import io.ogwars.cloud.text.PortalKind
import it.unimi.dsi.fastutil.shorts.ShortOpenHashSet
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.SectionPos
import net.minecraft.core.component.DataComponents
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.NetherPortalBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunkSection
import net.minecraft.world.level.chunk.PalettedContainer
import net.minecraft.world.level.chunk.PalettedContainerFactory
import net.minecraft.world.phys.HitResult

/** Portal blocks through Minecraft's own packets, one for each 16 × 16 × 16 blocks. */
class VanillaPortalBlocks(
    private val server: MinecraftServer,
) : PortalBlocks<ServerPlayer> {
    // The packet copies blocks out of a section, so each kind has one that holds nothing else.
    private val shown: Map<PortalKind, LevelChunkSection> by lazy {
        val containers = server.overworld().palettedContainerFactory()
        PortalKind.entries.associateWith { fullOf(it.toMinecraft(), containers) }
    }

    override fun draw(
        connection: ServerPlayer,
        surface: PortalSurface,
    ) = updates(surface.blocks) { shown.getValue(surface.kind) }.forEach(connection.connection::send)

    override fun restore(
        connection: ServerPlayer,
        world: String,
        blocks: Set<BlockPosition>,
    ) = server.onItsThread {
        val level = connection.level()
        if (WorldNames.of(level) == world) updates(blocks, level::section).forEach(connection.connection::send)
    }

    /** What stands in the blocks of [level], for its own thread. */
    fun look(level: ServerLevel): BlockLook =
        { block ->
            val at = BlockPos(block.x, block.y, block.z)
            val chunk =
                level.chunkSource.getChunkNow(
                    SectionPos.blockToSectionCoord(at.x),
                    SectionPos.blockToSectionCoord(at.z),
                )
            // Whatever is not loaded is no place to paint in, and shall not be loaded for it.
            chunk?.getBlockState(at)?.let { it.portalKind() ?: open(it, level, at) } ?: BlockKind.Solid
        }

    private fun open(
        state: BlockState,
        level: ServerLevel,
        at: BlockPos,
    ) = if (state.getCollisionShape(level, at).isEmpty) BlockKind.Open else BlockKind.Solid

    private fun fullOf(
        state: BlockState,
        containers: PalettedContainerFactory,
    ) = LevelChunkSection(PalettedContainer(state, containers.blockStatesStrategy()), containers.createForBiomes())
}

/** The packets that show [blocks] as they are in their [section], but for those whose section there is none of. */
internal fun updates(
    blocks: Set<BlockPosition>,
    section: (SectionPos) -> LevelChunkSection?,
): List<ClientboundSectionBlocksUpdatePacket> =
    blocks
        .map { BlockPos(it.x, it.y, it.z) }
        .groupBy(SectionPos::of)
        .mapNotNull { (at, inside) ->
            section(at)?.let { from ->
                val changes = inside.mapTo(ShortOpenHashSet(), SectionPos::sectionRelativePos)
                ClientboundSectionBlocksUpdatePacket(at, changes, from)
            }
        }

private fun ServerLevel.section(at: SectionPos): LevelChunkSection? =
    chunkSource.getChunkNow(at.x(), at.z())?.sections?.getOrNull(getSectionIndexFromSectionY(at.y()))

internal fun PortalKind.toMinecraft(): BlockState =
    when (this) {
        PortalKind.NETHER_X -> upright(Direction.Axis.X)
        PortalKind.NETHER_Z -> upright(Direction.Axis.Z)
        PortalKind.END -> Blocks.END_PORTAL.defaultBlockState()
    }

private fun upright(axis: Direction.Axis) =
    Blocks.NETHER_PORTAL.defaultBlockState().setValue(NetherPortalBlock.AXIS, axis)

internal fun BlockState.portalKind(): BlockKind.Portal? =
    PortalKind.entries.firstOrNull { it.toMinecraft() == this }?.let(BlockKind::Portal)

/** The blaze rod with which admins paint portals (D-0361): any one draws, but only while its holder paints. */
class VanillaPortalClicks(
    private val hub: PortalHub<ServerPlayer>,
    private val wands: PortalWands<ServerPlayer>,
    private val blocks: VanillaPortalBlocks,
    private val messages: Messages,
) {
    fun give(player: ServerPlayer) {
        if (player.inventory.contains { it.isWand() }) return
        val wand = ItemStack(Items.BLAZE_ROD)
        wand.set(DataComponents.ITEM_NAME, messages.text(Message.PORTAL_WAND).toMinecraft())
        player.inventory.add(wand)
        // What finds no room is gone for whoever plays in creative mode, without a word.
        if (player.inventory.contains { it.isWand() }) return
        player.sendSystemMessage(messages.prefixed(Message.PORTAL_WAND_NO_ROOM).toMinecraft())
    }

    /** A right click; true when it painted, so nothing else may come of it. */
    fun used(
        player: ServerPlayer,
        hand: InteractionHand,
    ): Boolean = clicked(player, hand, rightClick = true)

    /** A left click on a block; true when the wand did it. */
    fun struck(player: ServerPlayer): Boolean = clicked(player, InteractionHand.MAIN_HAND, rightClick = false)

    /** A swing, which alone tells of a click in the air; one at a block came to [struck] or [used] already. */
    fun swung(player: ServerPlayer) {
        if (player.pick(player.blockInteractionRange(), 1f, false).type == HitResult.Type.MISS) struck(player)
    }

    private fun clicked(
        player: ServerPlayer,
        hand: InteractionHand,
        rightClick: Boolean,
    ): Boolean {
        val draws = wands.draws(player.uuid)
        if (draws && player.getItemInHand(hand).isWand()) {
            wands
                .clicked(player.uuid, player, player.eye(), rightClick, blocks.look(player.level()))
                ?.reply(messages)
                ?.let { player.sendSystemMessage(it.toMinecraft()) }
        }
        // The server answers a click with what it has there, which wipes drawn blocks.
        hub.clicked(player.uuid)
        // A right click comes once for each hand, and what the other one holds shall not act while the rod paints.
        return draws && (player.getItemInHand(hand).isWand() || player.mainHandItem.isWand())
    }

    private fun ItemStack.isWand() = `is`(Items.BLAZE_ROD)

    private fun ServerPlayer.eye() = Position(WorldNames.of(level()), x, eyeY, z, yRot, xRot)
}
