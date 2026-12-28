package io.ogwars.cloud.bukkit

import io.ogwars.cloud.node.core.moderation.MuteGuard
import io.ogwars.cloud.node.core.runtime.ServerRuntime
import io.ogwars.cloud.text.RichText
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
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
class MuteListenerTest {
    private val server = MockBukkit.mock()
    private val steve = server.addPlayer("Steve")
    private val alex = server.addPlayer("Alex")
    private val mutes =
        mockk<MuteGuard> {
            every { refusal(any()) } returns null
            every { refusal(any(), any()) } returns null
            every { refusal(steve.uniqueId) } returns RichText.plain(MUTED)
            every { refusal(steve.uniqueId, "/msg Alex hi") } returns RichText.plain(MUTED)
        }

    init {
        val runtime = mockk<ServerRuntime>()
        every { runtime.mutes } returns mutes
        every { runtime.refusal(any(), any()) } answers { mutes.refusal(firstArg(), secondArg()) }
        server.pluginManager.registerEvents(MuteListener(runtime, InlineLine()), MockBukkit.createMockPlugin())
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
        val meta = ItemStack(Material.WRITABLE_BOOK).itemMeta as BookMeta
        return !called(PlayerEditBookEvent(player, 0, meta, meta, false)).isCancelled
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
    fun `a muted player's chat reaches nobody, and they read why`() {
        chat(steve) shouldBe false
        chat(alex) shouldBe true

        steve.nextMessage() shouldBe MUTED
        alex.nextMessage() shouldBe null
    }

    @Test
    fun `commands for talking are refused, others are not`() {
        command(steve, "/msg Alex hi") shouldBe false
        steve.nextMessage() shouldBe MUTED

        command(steve, "/spawn") shouldBe true
        command(alex, "/msg Alex hi") shouldBe true
        steve.nextMessage() shouldBe null
    }

    @Test
    fun `signs stay empty, and one placed without words is no message`() {
        sign(steve, "", "buy gold", "", "") shouldBe false
        steve.nextMessage() shouldBe MUTED

        sign(steve, "", " ", "", "") shouldBe true
        sign(alex, "", "buy gold", "", "") shouldBe true
        steve.nextMessage() shouldBe null
    }

    @Test
    fun `books keep what they said`() {
        book(steve) shouldBe false
        steve.nextMessage() shouldBe MUTED

        book(alex) shouldBe true
    }

    @Test
    fun `an anvil gives no new names, but repairs`() {
        taken(steve, before = null, after = "buy gold") shouldBe false
        taken(steve, before = "Sting", after = "buy gold") shouldBe false
        steve.nextMessage() shouldBe MUTED

        taken(steve, before = "Sting", after = "Sting") shouldBe true
        taken(steve, before = "Sting", after = null) shouldBe true
        taken(steve, before = null, after = "buy gold", slot = 0) shouldBe true
        taken(alex, before = null, after = "buy gold") shouldBe true
    }

    private companion object {
        const val MUTED = "You are muted"
    }
}
