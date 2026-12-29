package io.ogwars.cloud.paper

import io.ogwars.cloud.node.core.runtime.ServerRuntime
import com.destroystokyo.paper.event.player.PlayerPickupExperienceEvent
import com.destroystokyo.paper.profile.PlayerProfile
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import io.papermc.paper.event.player.PlayerServerFullCheckEvent
import net.kyori.adventure.text.Component
import org.bukkit.GameEvent
import org.bukkit.Location
import org.bukkit.attribute.Attribute
import org.bukkit.attribute.AttributeInstance
import org.bukkit.attribute.AttributeModifier
import org.bukkit.entity.ExperienceOrb
import org.bukkit.entity.Mob
import org.bukkit.entity.Player
import org.bukkit.event.Event
import org.bukkit.event.block.BlockReceiveGameEvent
import org.bukkit.event.player.PlayerAdvancementDoneEvent
import org.bukkit.plugin.Plugin
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import java.util.UUID

/** Through the server, which finds the listener by its annotations. */
class PaperHidingTest {
    private val server = MockBukkit.mock()
    private val rita = server.addPlayer("Rita")
    private val steve = server.addPlayer("Steve")
    private val plugin = MockBukkit.createMockPlugin()
    private val runtime =
        mockk<ServerRuntime> {
            every { visibility.isHidden(any()) } answers { firstArg<UUID>() == rita.uniqueId }
            every { admitsPastLimit(any()) } answers { firstArg<UUID>() == rita.uniqueId }
        }

    init {
        server.pluginManager.registerEvents(PaperHiding(runtime), plugin)
    }

    @AfterEach
    fun unmock() = MockBukkit.unmock()

    private fun <E : Event> called(event: E): E = event.also(server.pluginManager::callEvent)

    /** What became of the same thing for the hidden Rita and for Steve. */
    private fun <T> both(what: (Player) -> T): List<T> = listOf(what(rita), what(steve))

    @Test
    fun `a full server takes a hidden moderator, who takes no place`() {
        fun admitted(
            player: Player,
            full: Boolean,
        ): Boolean {
            val profile = mockk<PlayerProfile> { every { id } returns player.uniqueId }
            return called(PlayerServerFullCheckEvent(profile, Component.empty(), full)).isAllowed
        }

        both { admitted(it, full = true) } shouldBe listOf(true, false)
        both { admitted(it, full = false) } shouldBe listOf(true, true)
    }

    @Test
    fun `neither advancements, orbs nor sculk sensors tell of them`() {
        val told = Component.text("has made an advancement")
        val orb = rita.world.spawn(rita.location, ExperienceOrb::class.java)

        both { called(PlayerAdvancementDoneEvent(it, mockk(), told)).message() } shouldBe listOf(null, told)
        both { called(PlayerPickupExperienceEvent(it, orb)).isCancelled } shouldBe listOf(true, false)
        both {
            called(BlockReceiveGameEvent(GameEvent.STEP, it.world.getBlockAt(0, 0, 0), it)).isCancelled
        } shouldBe listOf(true, false)
    }

    @Test
    fun `a game that shows everybody to everybody shows no hidden moderator`() {
        val line = PaperLine(plugin, folia = false)
        val game = MockBukkit.createMockPlugin("Game")

        line.draw(steve, rita, seen = false)
        steve.hidePlayer(game, rita)
        steve.showPlayer(game, rita)
        steve.canSee(rita) shouldBe false

        line.draw(steve, rita, seen = true)
        steve.canSee(rita) shouldBe true
    }

    @Test
    fun `a mob that hunts them already gives up, one that hunts somebody else goes on`() {
        val moderator = mockk<Player>(relaxed = true)
        val hunter = mockk<Mob>(relaxUnitFun = true) { every { target } returns moderator }
        val other = mockk<Mob> { every { target } returns steve }
        every { moderator.getNearbyEntities(any(), any(), any()) } returns listOf(hunter, other, steve)
        val folia =
            mockk<Plugin> {
                every { namespace() } returns "ogcloud"
                every { server.isOwnedByCurrentRegion(any<Location>(), any()) } returns true
            }

        PaperLine(folia, folia = true).conceal(moderator, hidden = true)

        verify(exactly = 1) { hunter.target = null }
        verify(exactly = 0) { other.target = any() }
    }

    @Test
    fun `they push nobody, delay no night and have no dot in the locator bar`() {
        val line = PaperLine(plugin, folia = false)
        val applied = mutableSetOf<AttributeModifier>()
        // MockBukkit does not know this attribute yet. Like the server's own, it takes no modifier twice.
        val dot =
            mockk<AttributeInstance> {
                every { addTransientModifier(any()) } answers { check(applied.add(firstArg())) }
                every { removeModifier(any<AttributeModifier>()) } answers { applied.remove(firstArg()) }
            }
        val player =
            mockk<Player>(relaxed = true) { every { getAttribute(Attribute.WAYPOINT_TRANSMIT_RANGE) } returns dot }

        repeat(2) { line.conceal(player, hidden = true) }
        applied.map { it.operation to it.amount } shouldBe listOf(AttributeModifier.Operation.MULTIPLY_SCALAR_1 to -1.0)
        repeat(2) { line.conceal(player, hidden = false) }
        applied shouldBe emptySet()
        verifyOrder {
            player.isCollidable = false
            player.isSleepingIgnored = true
            player.isCollidable = true
            player.isSleepingIgnored = false
        }
    }
}
