package io.ogwars.cloud.examples.lobby

import io.ogwars.cloud.examples.core.FakeCloud
import io.ogwars.cloud.examples.core.GameNetwork
import io.ogwars.cloud.examples.core.Signals
import io.ogwars.cloud.examples.core.TestClock
import io.ogwars.cloud.examples.core.text.Texts
import io.ogwars.cloud.examples.lobby.menu.Menu
import io.ogwars.cloud.examples.lobby.menu.Menus
import io.ogwars.cloud.examples.lobby.world.Builders
import io.ogwars.cloud.examples.lobby.world.Protection
import io.ogwars.cloud.sdk.NpcClick
import io.ogwars.cloud.sdk.RuntimeNpc
import io.ogwars.cloud.sdk.RuntimeNpcs
import io.mockk.every
import io.mockk.mockk
import io.papermc.paper.entity.TeleportFlag
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.BlockFace
import org.bukkit.entity.Player
import org.bukkit.event.block.Action
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerTeleportEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.Plugin
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.simulate.entity.PlayerSimulation
import org.mockbukkit.mockbukkit.world.WorldMock
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.function.Consumer

/** A lobby on a server in memory, with the config `lobby.yml` and a real database. */
class TestLobby : AutoCloseable {
    val server = MockBukkit.mock()
    val world = TestWorld().also(server::addWorld)
    val clock = TestClock()
    val cloud = FakeCloud()
    private val plugin = MockBukkit.createMockPlugin("Lobby")
    private val tables = LobbyTables(clock)
    val database = tables.database
    val network = GameNetwork(database, Signals(cloud.channels), clock)

    /** The commands that menus had the proxy run. */
    val commands = mutableListOf<String>()
    private var npc: Consumer<NpcClick>? = null
    private val builder =
        mockk<RuntimeNpc.Builder> {
            every { location(any(), any(), any(), any(), any(), any()) } returns this@mockk
            every { title(any()) } returns this@mockk
            every { subtitle(any()) } returns this@mockk
            every { lookAtPlayers(any()) } returns this@mockk
            every { onClick(any()) } answers {
                npc = firstArg()
                this@mockk
            }
            every { spawn() } returns mockk()
        }
    private val npcs = mockk<RuntimeNpcs> { every { create("lobby-rewards") } returns builder }
    internal val parts: LobbyParts

    init {
        cloud.add("l-1", "lobby", 50, 3)
        cloud.channels.subscribe("examples.network") { commands += it.payload().decodeToString() }
        val texts = Texts.read(Files.createTempDirectory("texts"), LobbyPlugin::class.java)
        val lobby = Lobby(plugin, cloud.server("l-1", npcs), network, database, texts, clock)
        val builders = Builders(server::getWorlds)
        val config = Config.read(server, File(checkNotNull(javaClass.getResource("/lobby.yml")).toURI()))
        parts = LobbyParts(lobby, builders, config, world)
        Protection(builders).register(plugin)
        listOf(parts.arrival, LobbyListener(parts), Menus()).forEach { server.pluginManager.registerEvents(it, plugin) }
    }

    fun joins(
        name: String,
        vararg permissions: String,
        id: UUID = UUID.randomUUID(),
    ): PlayerMock {
        tables.player(name, id)
        val player = TestPlayer(server, name, id)
        permissions.forEach { player.addAttachment(plugin, it, true) }
        server.addPlayer(player)
        server.scheduler.performOneTick()
        return player
    }

    fun coins(
        player: Player,
        amount: Long,
    ) {
        network.coins.give(player.uniqueId, amount).join()
    }

    /** Right-clicks with what is in a slot of the hotbar. */
    fun use(
        player: PlayerMock,
        slot: Int,
    ): PlayerInteractEvent {
        val item = player.inventory.getItem(slot)
        val event =
            PlayerInteractEvent(
                player,
                Action.RIGHT_CLICK_AIR,
                item,
                null,
                org.bukkit.block.BlockFace.SELF,
                EquipmentSlot.HAND,
            )
        server.pluginManager.callEvent(event)
        return event
    }

    fun click(
        player: PlayerMock,
        slot: Int,
        type: ClickType = ClickType.LEFT,
    ) {
        PlayerSimulation(player).simulateInventoryClick(player.openInventory, type, slot)
    }

    /** What stands in the open menu, by slot: the name of each item and what is below it. */
    fun menu(player: PlayerMock): Map<Int, String> {
        // MockBukkit has none at all while no menu is open.
        val top: Inventory? = player.openInventory.topInventory
        val menu = top?.takeIf { it.holder is Menu } ?: return emptyMap()
        return (0 until menu.size).mapNotNull { slot -> menu.getItem(slot)?.let { slot to words(it) } }.toMap()
    }

    fun clickNpc(player: Player) =
        checkNotNull(npc).accept(
            object : NpcClick {
                override val player = player.uniqueId
                override val rightClick = true
            },
        )

    fun words(text: Component): String = PLAIN.serialize(text)

    private fun words(item: ItemStack) =
        (listOfNotNull(item.itemMeta.displayName()) + item.lore().orEmpty()).joinToString(" | ", transform = ::words)

    fun ticks(ticks: Long) = server.scheduler.performTicks(ticks)

    override fun close() = MockBukkit.unmock()

    private companion object {
        val PLAIN = PlainTextComponentSerializer.plainText()
    }
}

/** Knows what MockBukkit's player does not. */
class TestPlayer(
    private val on: ServerMock,
    name: String,
    id: UUID,
) : PlayerMock(on, name, id) {
    override fun isConnected() = on.getPlayer(uniqueId) === this

    override fun teleportAsync(
        to: Location,
        cause: PlayerTeleportEvent.TeleportCause,
        vararg flags: TeleportFlag,
    ): CompletableFuture<Boolean> = CompletableFuture.completedFuture(teleport(to))
}

/** Knows what MockBukkit's world does not. */
class TestWorld : WorldMock(Material.STONE, GROUND) {
    init {
        name = "world"
    }

    override fun addPluginChunkTicket(
        x: Int,
        z: Int,
        plugin: Plugin,
    ) = true

    private companion object {
        const val GROUND = 3
    }
}
