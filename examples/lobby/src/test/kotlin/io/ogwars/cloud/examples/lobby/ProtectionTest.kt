package io.ogwars.cloud.examples.lobby

import io.ogwars.cloud.examples.lobby.world.Builders
import io.ogwars.cloud.examples.lobby.world.Protection
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.bukkit.Material
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.entity.Snowball
import org.bukkit.event.Cancellable
import org.bukkit.event.Event
import org.bukkit.event.block.Action
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPhysicsEvent
import org.bukkit.event.entity.CreatureSpawnEvent
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.weather.WeatherChangeEvent
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.simulate.entity.PlayerSimulation
import java.lang.reflect.Modifier
import java.net.JarURLConnection
import java.util.UUID

class ProtectionTest {
    private val server = MockBukkit.mock()
    private val world = server.addSimpleWorld("world")
    private val builders = Builders(server::getWorlds)
    private val protection = Protection(builders)

    @AfterEach
    fun unmock() = MockBukkit.unmock()

    private fun refused(event: Event): Boolean {
        protection.judge(event)
        return runCatching { verify { (event as Cancellable).isCancelled = true } }.isSuccess
    }

    @ParameterizedTest
    @MethodSource("natural")
    fun `nothing happens to the map by itself`(kind: Class<out Event>) {
        refused(io.mockk.mockkClass(kind.kotlin, relaxed = true)) shouldBe true
    }

    @Test
    fun `an event of Paper that could change the map is refused, or known to be harmless`() {
        val missing =
            (events("org/bukkit/event/block/") + events("io/papermc/paper/event/block/"))
                .plus(events("com/destroystokyo/paper/event/block/") + events("org/bukkit/event/hanging/"))
                .filter { kind -> Protection.EVENTS.none { it.isAssignableFrom(kind) } }
                .map { it.simpleName } - HARMLESS
        missing.shouldBeEmpty()
    }

    @Test
    fun `doors open where the config says so, and nothing else does`() {
        fun click(
            on: Material,
            how: Action = Action.RIGHT_CLICK_BLOCK,
        ) = mockk<PlayerInteractEvent>(relaxed = true) {
            every { action } returns how
            every { clickedBlock } returns mockk { every { type } returns on }
        }

        fun halves(of: Material) =
            mockk<BlockPhysicsEvent>(relaxed = true) { every { block } returns mockk { every { type } returns of } }

        refused(click(Material.SPRUCE_DOOR)) shouldBe true
        refused(halves(Material.SPRUCE_DOOR)) shouldBe true
        protection.opensDoors = true
        refused(click(Material.SPRUCE_DOOR)) shouldBe false
        refused(halves(Material.SPRUCE_DOOR)) shouldBe false
        refused(click(Material.SPRUCE_DOOR, Action.LEFT_CLICK_BLOCK)) shouldBe true
        listOf(Material.BARREL, Material.LEVER, Material.SPRUCE_TRAPDOOR).forEach { refused(click(it)) shouldBe true }
        refused(halves(Material.SAND)) shouldBe true
    }

    @Test
    fun `players break and place nothing, in creative mode neither, until they say that they build`() {
        protection.register(MockBukkit.createMockPlugin())
        val steve = server.addPlayer()
        val hands = PlayerSimulation(steve)
        val block = world.getBlockAt(0, 64, 0).apply { type = Material.STONE }

        steve.gameMode = org.bukkit.GameMode.CREATIVE
        hands.simulateBlockBreak(block)?.isCancelled shouldBe true
        block.type shouldBe Material.STONE
        hands.simulateBlockPlace(Material.DIRT, block.location.add(0.0, 1.0, 0.0))?.isCancelled shouldBe true

        world.isAutoSave = false
        builders.toggle(steve.uniqueId) shouldBe true
        world.isAutoSave shouldBe true
        hands.simulateBlockBreak(block)?.isCancelled shouldBe false
        block.type shouldBe Material.AIR

        builders.toggle(steve.uniqueId) shouldBe false
        block.type = Material.STONE
        hands.simulateBlockBreak(block)?.isCancelled shouldBe true
    }

    @Test
    fun `nobody is hurt, not by a builder either, who may clear away what stands on the map`() {
        val builder = mockk<Player> { every { uniqueId } returns UUID.randomUUID() }
        builders.toggle(builder.uniqueId)
        val ball = mockk<Snowball> { every { shooter } returns builder }

        fun damage(
            to: Entity,
            by: Entity,
            how: EntityDamageEvent.DamageCause = EntityDamageEvent.DamageCause.ENTITY_ATTACK,
        ) = refused(
            mockk<EntityDamageByEntityEvent>(relaxed = true) {
                every { entity } returns to
                every { damager } returns by
                every { cause } returns how
            },
        )
        val stand = mockk<Entity>()
        val stranger = mockk<Player> { every { uniqueId } returns UUID.randomUUID() }
        damage(stranger, builder) shouldBe true
        damage(stand, stranger) shouldBe true
        damage(stand, ball) shouldBe false
        damage(stand, stranger, EntityDamageEvent.DamageCause.KILL) shouldBe false
    }

    @Test
    fun `plugins may bring creatures, and the weather may clear up`() {
        fun spawn(reason: CreatureSpawnEvent.SpawnReason) =
            refused(mockk<CreatureSpawnEvent>(relaxed = true) { every { spawnReason } returns reason })

        fun weather(storm: Boolean) =
            refused(mockk<WeatherChangeEvent>(relaxed = true) { every { toWeatherState() } returns storm })
        spawn(CreatureSpawnEvent.SpawnReason.CUSTOM) shouldBe false
        spawn(CreatureSpawnEvent.SpawnReason.NATURAL) shouldBe true
        weather(storm = false) shouldBe false
        weather(storm = true) shouldBe true
    }

    @Test
    fun `builders use what stands on the map`() {
        val player = mockk<Player> { every { uniqueId } returns UUID.randomUUID() }

        fun interact() =
            refused(mockk<PlayerInteractEvent>(relaxed = true) { every { this@mockk.player } returns player })

        fun breaks() = refused(mockk<BlockBreakEvent>(relaxed = true) { every { this@mockk.player } returns player })
        listOf(interact(), breaks()) shouldBe listOf(true, true)
        builders.toggle(player.uniqueId)
        listOf(interact(), breaks()) shouldBe listOf(false, false)
        builders.left(player.uniqueId)
        listOf(interact(), breaks()) shouldBe listOf(true, true)
    }

    private fun events(folder: String): List<Class<*>> {
        val jar =
            BlockBreakEvent::class.java.classLoader
                .getResource(folder)
                ?.openConnection() as JarURLConnection
        return jar.jarFile
            .entries()
            .asSequence()
            .map { it.name }
            .filter { it.startsWith(folder) && it.endsWith("Event.class") }
            .map { Class.forName(it.removeSuffix(".class").replace('/', '.')) }
            .filter { Cancellable::class.java.isAssignableFrom(it) && !Modifier.isAbstract(it.modifiers) }
            // Paper's older ones, each of which has a newer one beside it.
            .filterNot { it.isAnnotationPresent(java.lang.Deprecated::class.java) }
            .toList()
    }

    private companion object {
        /** They ring, light up, show or cook something, but leave every block what it is; most never come up here. */
        val HARMLESS =
            setOf(
                "AnvilDamagedEvent",
                "BeaconEffectEvent",
                "BellRevealRaiderEvent",
                "BellRingEvent",
                "BlockCookEvent",
                "BlockDropItemEvent",
                "BlockReceiveGameEvent",
                "NotePlayEvent",
                "TargetHitEvent",
                "VaultDisplayItemEvent",
            )

        /** Those that do not ask who is behind it in a way of their own. */
        @JvmStatic
        fun natural() =
            Protection.EVENTS - setOf(CreatureSpawnEvent::class.java, WeatherChangeEvent::class.java) -
                setOf(org.bukkit.event.weather.ThunderChangeEvent::class.java)
    }
}
