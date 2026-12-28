package io.ogwars.cloud.bukkit

import io.ogwars.cloud.node.core.command.prefixed
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.portal.BlockKind
import io.ogwars.cloud.portal.PortalHub
import io.ogwars.cloud.portal.PortalWands
import io.ogwars.cloud.portal.Stroke
import io.ogwars.cloud.text.toLegacy
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.bukkit.Material
import org.bukkit.block.BlockFace
import org.bukkit.entity.Player
import org.bukkit.event.block.Action
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit

class PortalClicksTest {
    private val server = MockBukkit.mock()
    private val steve = server.addPlayer("Steve")
    private val hub = mockk<PortalHub<Player>>(relaxed = true)
    private val wands = mockk<PortalWands<Player>>(relaxed = true)
    private val messages = Messages.load()
    private val line = InlineLine()
    private val wand = PortalWand(server, line, messages)
    private val blocks = mockk<BukkitPortalBlocks> { every { look(any()) } returns { BlockKind.Open } }
    private val clicks = PortalClicks(hub, wands, wand, blocks, line, messages)

    @AfterEach
    fun unmock() = MockBukkit.unmock()

    private fun click(
        action: Action,
        item: Material?,
        hand: EquipmentSlot = EquipmentSlot.HAND,
    ): PlayerInteractEvent =
        PlayerInteractEvent(
            steve,
            action,
            item?.let(::ItemStack),
            null,
            BlockFace.SELF,
            hand,
        ).also(clicks::onClick)

    private fun strokes(
        rightClick: Boolean,
        stroke: Stroke?,
    ) = every { wands.clicked(steve.uniqueId, steve, any(), rightClick, any()) } returns stroke

    @Test
    fun `while somebody paints, clicks with the rod paint and do nothing else`() {
        every { wands.draws(steve.uniqueId) } returns true
        strokes(rightClick = true, stroke = null)
        strokes(rightClick = false, stroke = Stroke.OutOfReach)

        click(Action.RIGHT_CLICK_BLOCK, Material.BLAZE_ROD).useInteractedBlock() shouldBe
            org.bukkit.event.Event.Result.DENY
        steve.nextMessage() shouldBe null
        click(Action.LEFT_CLICK_AIR, Material.BLAZE_ROD)
        steve.nextMessage() shouldBe messages.prefixed(Message.PORTAL_DRAWING_OUT_OF_REACH).toLegacy()

        verify { wands.clicked(steve.uniqueId, steve, steve.eyeLocation.toPosition(), true, any()) }
        verify(exactly = 2) { hub.clicked(steve.uniqueId) }
    }

    @Test
    fun `other items, and the rod of somebody who paints nothing, keep their clicks`() {
        every { wands.draws(steve.uniqueId) } returns true
        click(Action.RIGHT_CLICK_BLOCK, Material.STONE)
        every { wands.draws(steve.uniqueId) } returns false
        click(Action.RIGHT_CLICK_BLOCK, Material.BLAZE_ROD)

        verify(exactly = 0) { wands.clicked(any(), any(), any(), any(), any()) }
        verify(exactly = 2) { hub.clicked(steve.uniqueId) }
    }

    @Test
    fun `what the other hand holds does nothing while the rod paints, but pressure plates do`() {
        every { wands.draws(steve.uniqueId) } returns true
        steve.inventory.setItemInMainHand(ItemStack(Material.BLAZE_ROD))

        click(Action.RIGHT_CLICK_BLOCK, Material.TORCH, EquipmentSlot.OFF_HAND).useItemInHand() shouldBe
            org.bukkit.event.Event.Result.DENY
        click(Action.PHYSICAL, null).useItemInHand() shouldBe org.bukkit.event.Event.Result.DEFAULT

        verify(exactly = 0) { wands.clicked(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `an admin without room for the rod is told so`() {
        steve.inventory.contents =
            Array(steve.inventory.size) { ItemStack(Material.STONE, Material.STONE.maxStackSize) }

        wand.give(steve.uniqueId)

        steve.nextMessage() shouldBe messages.prefixed(Message.PORTAL_WAND_NO_ROOM).toLegacy()
    }

    @Test
    fun `an admin gets one named rod, not another one each time`() {
        repeat(2) { wand.give(steve.uniqueId) }

        steve.inventory.contents
            .filterNotNull()
            .single()
            .let { it.type to it.amount } shouldBe (Material.BLAZE_ROD to 1)
    }
}
