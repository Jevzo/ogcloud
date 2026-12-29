package io.ogwars.cloud.bukkit

import io.ogwars.cloud.node.core.moderation.WritingGuard
import io.ogwars.cloud.node.core.runtime.ServerRuntime
import io.ogwars.cloud.text.RichText
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.bukkit.Material
import org.bukkit.block.sign.Side
import org.bukkit.entity.Player
import org.bukkit.event.Event
import org.bukkit.event.block.SignChangeEvent
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryAction
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryType
import org.bukkit.event.player.AsyncPlayerChatEvent
import org.bukkit.event.player.PlayerCommandPreprocessEvent
import org.bukkit.event.player.PlayerEditBookEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.BookMeta
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit

/** Through the server, which finds the listener by its annotations. */
@Suppress("DEPRECATION") // The shared code builds against the 1.8 API, whose texts are strings.
class WritingListenerTest {
    private val server = MockBukkit.mock()
    private val steve = server.addPlayer("Steve")
    private val alex = server.addPlayer("Alex")
    private val guard =
        mockk<WritingGuard> {
            every { said(any(), any()) } returns null
            every { ran(any(), any()) } returns null
            every { wrote(any(), any()) } returns null
            every { said(steve.uniqueId, "hi") } returns RichText.plain(REFUSED)
            every { ran(steve.uniqueId, "/msg Alex hi") } returns RichText.plain(REFUSED)
            every { wrote(steve.uniqueId, any()) } returns RichText.plain(REFUSED)
        }

    init {
        val runtime = mockk<ServerRuntime>()
        every { runtime.writing } returns guard
        server.pluginManager.registerEvents(WritingListener(runtime, InlineLine()), MockBukkit.createMockPlugin())
    }

    @AfterEach
    fun unmock() = MockBukkit.unmock()

    private fun <E : Event> called(event: E): E = event.also(server.pluginManager::callEvent)

    private fun chat(player: Player): Boolean {
        val event = AsyncPlayerChatEvent(true, player, "hi", mutableSetOf<Player>(steve, alex))
        server.scheduler.executeAsyncEvent(event).get()
        return !event.isCancelled
    }

    private fun command(
        player: Player,
        typed: String,
    ): Boolean = !called(PlayerCommandPreprocessEvent(player, typed)).isCancelled

    private fun sign(
        player: Player,
        vararg lines: String,
    ): Boolean {
        val block = steve.world.getBlockAt(0, 0, 0)
        return !called(SignChangeEvent(block, player, arrayOf(*lines), Side.FRONT)).isCancelled
    }

    private fun book(player: Player): Boolean {
        val before = ItemStack(Material.WRITABLE_BOOK).itemMeta as BookMeta
        val after = before.clone().apply { pages = listOf("First", "Second") }
        return !called(PlayerEditBookEvent(player, 0, before, after, false)).isCancelled
    }

    private fun named(name: String?): ItemStack =
        ItemStack(Material.DIAMOND_SWORD).apply { itemMeta = itemMeta.apply { setDisplayName(name) } }

    private fun taken(
        player: Player,
        before: String?,
        after: String?,
        slot: Int = 2,
    ): Boolean {
        val anvil = server.createInventory(null, InventoryType.ANVIL)
        anvil.setItem(0, named(before))
        anvil.setItem(2, named(after))
        val view = checkNotNull(player.openInventory(anvil))
        val event =
            InventoryClickEvent(view, InventoryType.SlotType.RESULT, slot, ClickType.LEFT, InventoryAction.PICKUP_ALL)
        return !called(event).isCancelled
    }

    @Test
    fun `chat that is held back reaches nobody, and its writer reads why`() {
        chat(steve) shouldBe false
        chat(alex) shouldBe true

        steve.nextMessage() shouldBe REFUSED
        alex.nextMessage() shouldBe null
    }

    @Test
    fun `commands for talking are refused, others are not`() {
        command(steve, "/msg Alex hi") shouldBe false
        steve.nextMessage() shouldBe REFUSED

        command(steve, "/spawn") shouldBe true
        command(alex, "/msg Alex hi") shouldBe true
        steve.nextMessage() shouldBe null
    }

    @Test
    fun `signs stay empty, and one placed without words is no message`() {
        sign(steve, "", "buy", "gold", "") shouldBe false
        steve.nextMessage() shouldBe REFUSED
        verify { guard.wrote(steve.uniqueId, listOf("buy gold")) }

        sign(steve, "", " ", "", "") shouldBe true
        sign(alex, "", "buy gold", "", "") shouldBe true
        steve.nextMessage() shouldBe null
    }

    @Test
    fun `books keep what they said`() {
        book(steve) shouldBe false
        steve.nextMessage() shouldBe REFUSED

        book(alex) shouldBe true
        verify { guard.wrote(alex.uniqueId, listOf("First", "Second")) }
    }

    @Test
    fun `an anvil gives no new names, but repairs`() {
        taken(steve, before = null, after = "buy gold") shouldBe false
        taken(steve, before = "Sting", after = "buy gold") shouldBe false
        steve.nextMessage() shouldBe REFUSED

        taken(steve, before = "Sting", after = "Sting") shouldBe true
        taken(steve, before = "Sting", after = null) shouldBe true
        taken(steve, before = null, after = "buy gold", slot = 0) shouldBe true
        taken(alex, before = null, after = "buy gold") shouldBe true
        verify { guard.wrote(alex.uniqueId, listOf("buy gold")) }
    }

    private companion object {
        const val REFUSED = "You cannot write that"
    }
}
