package io.ogwars.cloud.bukkit

import io.ogwars.cloud.node.core.runtime.OnlinePlayer
import io.ogwars.cloud.node.core.visibility.Sight
import io.ogwars.cloud.node.core.visibility.Visibility
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import net.kyori.adventure.text.Component
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.BlockFace
import org.bukkit.damage.DamageSource
import org.bukkit.damage.DamageType
import org.bukkit.entity.Player
import org.bukkit.entity.Zombie
import org.bukkit.event.Event
import org.bukkit.event.block.Action
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.EntityDamageEvent.DamageCause
import org.bukkit.event.entity.EntityTargetEvent
import org.bukkit.event.player.PlayerCommandPreprocessEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerPickupItemEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import java.util.UUID

/** Through the server, which finds the listener by its annotations. */
@Suppress("DEPRECATION") // The shared code builds against the 1.8 API.
class HiddenListenerTest {
    private val server = MockBukkit.mock()
    private val rita = server.addPlayer("Rita")
    private val steve = server.addPlayer("Steve")
    private val hidden = mutableSetOf(rita.uniqueId)
    private val visibility =
        mockk<Visibility> {
            every { isHidden(any()) } answers { firstArg<UUID>() in hidden }
            every { sees(any(), any()) } answers { secondArg<UUID>() !in hidden }
        }
    private val line = InlineLine()
    private val sight = Sight(server::getOnlinePlayers, Player::getUniqueId, { visibility }, line)
    private val platform = BukkitPlatform(server, "s-1", mockk(relaxed = true), mockk(), mockk(), sight, line, mockk())

    init {
        server.pluginManager.registerEvents(
            HiddenListener(visibility) { _, it ->
                "/tell - hi".takeIf { _ ->
                    "Rita" in
                        it
                }
            },
            MockBukkit.createMockPlugin(),
        )
    }

    @AfterEach
    fun unmock() = MockBukkit.unmock()

    private fun <E : Event> called(event: E): E = event.also(server.pluginManager::callEvent)

    /** What became of the same thing for the hidden Rita and for Steve. */
    private fun <T> both(what: (Player) -> T): List<T> = listOf(what(rita), what(steve))

    @Test
    fun `nobody reads that a hidden moderator came or went`() {
        val text = Component.text("somebody")

        both { called(PlayerJoinEvent(it, text)).joinMessage() } shouldContainExactly listOf(null, text)
        both {
            called(
                PlayerQuitEvent(it, text, PlayerQuitEvent.QuitReason.DISCONNECTED),
            ).quitMessage()
        } shouldContainExactly
            listOf(null, text)
    }

    @Test
    fun `a whisper to them goes to nobody`() {
        listOf("/tell Rita hi", "/tell Steve hi").map {
            called(PlayerCommandPreprocessEvent(steve, it)).message
        } shouldBe listOf("/tell - hi", "/tell Steve hi")
    }

    @Test
    fun `whoever leaves before their turn comes is not hidden there for good`() {
        val waiting = mutableListOf<Runnable>()
        val later =
            object : BukkitLine by line {
                override fun player(
                    player: Player,
                    task: Runnable,
                ) {
                    waiting += task
                }
            }
        BukkitPlatform(
            server,
            "s-1",
            mockk(),
            mockk(),
            mockk(),
            sight,
            later,
            mockk(),
        ).ranksChanged(setOf(rita.uniqueId))

        rita.disconnect()
        waiting.single().run()

        line.concealed shouldBe emptySet()
        steve.canSee(rita) shouldBe true
    }

    @Test
    fun `nothing around them gives them away`() {
        val zombie = rita.world.spawn(rita.location, Zombie::class.java)
        val plate = rita.world.getBlockAt(0, 5, 0)
        val item = rita.world.dropItem(rita.location, ItemStack(Material.STONE))

        both {
            called(
                EntityTargetEvent(zombie, it, EntityTargetEvent.TargetReason.CLOSEST_PLAYER),
            ).isCancelled
        } shouldBe
            listOf(true, false)
        both { called(PlayerInteractEvent(it, Action.PHYSICAL, null, plate, BlockFace.UP)).isCancelled } shouldBe
            listOf(true, false)
        both { called(PlayerPickupItemEvent(it, item, 0)).isCancelled } shouldBe listOf(true, false)
        // Whatever they do themselves works.
        called(
            PlayerInteractEvent(rita, Action.RIGHT_CLICK_BLOCK, null, plate, BlockFace.UP),
        ).useInteractedBlock() shouldBe
            Event.Result.ALLOW
    }

    @Test
    fun `they come to no harm, but do not fall for ever`() {
        fun harmed(
            player: Player,
            cause: DamageCause,
        ): Boolean {
            val source = DamageSource.builder(DamageType.GENERIC).build()
            return !called(EntityDamageEvent(player, cause, source, 1.0)).isCancelled
        }

        both { harmed(it, DamageCause.FALL) } shouldBe listOf(false, true)
        listOf(DamageCause.VOID, DamageCause.KILL).map { harmed(rita, it) } shouldBe listOf(true, true)
    }

    @Test
    fun `the server keeps a hidden moderator out of sight until they show themselves`() {
        platform.ranksChanged(setOf(rita.uniqueId))
        both { it.canSee(rita) to it.canSee(steve) } shouldBe listOf(true to true, false to true)
        line.concealed shouldBe setOf(rita)

        hidden.clear()
        platform.ranksChanged(setOf(rita.uniqueId))
        steve.canSee(rita) shouldBe true
        line.concealed shouldBe emptySet()
    }

    @Test
    fun `a moderator is put where the player stands, if both are here`() {
        steve.teleport(Location(steve.world, 7.5, 70.0, -3.5, 90f, 10f))

        platform.bringBeside(rita.uniqueId, steve.uniqueId).join() shouldBe true
        platform.bringBeside(rita.uniqueId, UUID.randomUUID()).join() shouldBe false

        rita.location shouldBe steve.location
        platform.onlinePlayers().contains(OnlinePlayer(rita.uniqueId, "Rita", "s-1")) shouldBe true
    }
}
