package io.ogwars.cloud.npc

import io.ogwars.cloud.contracts.events.v1.RoutingStrategy
import io.ogwars.cloud.contracts.events.v1.ServerState
import io.ogwars.cloud.contracts.node.v1.Location
import io.ogwars.cloud.contracts.node.v1.NpcAction
import io.ogwars.cloud.contracts.node.v1.NpcTransfer
import io.ogwars.cloud.contracts.node.v1.ServerInfo
import io.ogwars.cloud.node.core.query.NodeQueries
import io.ogwars.cloud.node.core.text.StoredTexts
import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.text.toLegacy
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CompletableFuture.completedFuture
import java.util.concurrent.CompletableFuture.failedFuture
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import io.ogwars.cloud.contracts.node.v1.Npc as ManagedNpc
import io.ogwars.cloud.sdk.RoutingStrategy as SdkRoutingStrategy

/** Records what each player was sent. */
class RecordingPackets : NpcPackets<Unit> {
    val sent = mutableListOf<String>()

    override fun prepare(connection: Unit) {
        sent += "prepare"
    }

    override fun spawn(
        connection: Unit,
        npc: ShownNpc,
        lines: List<RichText>,
    ) {
        sent += "spawn ${npc.spec.id} ${lines.map { it.toLegacy() }}"
    }

    override fun rename(
        connection: Unit,
        lineId: Int,
        text: RichText,
    ) {
        sent += "rename ${text.toLegacy()}"
    }

    override fun look(
        connection: Unit,
        npc: ShownNpc,
        yaw: Float,
        pitch: Float,
    ) {
        sent += "look ${npc.spec.id}"
    }

    override fun despawn(
        connection: Unit,
        npc: ShownNpc,
    ) {
        sent += "despawn ${npc.spec.id}"
    }
}

class NpcHubTest {
    private val packets = RecordingPackets()
    private val npcs = mutableListOf<ManagedNpc>()
    private val servers = mutableListOf<ServerInfo>()
    private val queries =
        mockk<NodeQueries> {
            every { npcs("lobby") } answers { completedFuture(npcs.toList()) }
            every { servers("bedwars") } answers { completedFuture(servers.toList()) }
        }
    private val transfers = mutableListOf<Triple<UUID, String, SdkRoutingStrategy?>>()
    private val tasks = mutableListOf<Runnable>()
    private val scheduler =
        mockk<ScheduledExecutorService>(relaxed = true) {
            val task = slot<Runnable>()
            every { scheduleAtFixedRate(capture(task), any(), any(), TimeUnit.MILLISECONDS) } answers {
                tasks += task.captured
                mockk<ScheduledFuture<*>>(relaxed = true)
            }
        }
    private var now = Instant.parse("2026-11-03T12:00:00Z")
    private val clock =
        object : Clock() {
            override fun getZone(): ZoneId = ZoneOffset.UTC

            override fun withZone(zone: ZoneId?) = this

            override fun instant() = now
        }
    private val hub =
        NpcHub(packets, queries, "lobby", { player, group, strategy ->
            transfers +=
                Triple(player, group, strategy)
        }, scheduler, clock, StoredTexts())
    private val steve = UUID.randomUUID()
    private val shop =
        ManagedNpc
            .newBuilder()
            .setNpcId("0192d2c1-0000-7000-8000-00000000000a")
            .setGroupId("lobby")
            .setLocation(
                Location
                    .newBuilder()
                    .setWorld("world")
                    .setX(0.0)
                    .setY(64.0)
                    .setZ(0.0),
            ).setTitle("<green>Bedwars")
            .setSubtitle("{players} playing on {servers}")
            .setLookAtPlayers(true)
            .setRightClick(
                NpcAction.newBuilder().setTransfer(
                    NpcTransfer
                        .newBuilder()
                        .setGroupId(
                            "bedwars",
                        ).setRoutingStrategy(RoutingStrategy.ROUTING_STRATEGY_MOST_FILLED),
                ),
            ).build()
    private val shopId = NpcHub.MANAGED + shop.npcId

    private fun viewer(
        x: Double,
        world: String = "world",
    ) = NpcViewer(steve, NpcLocation(world, x, 64.0, 0.0), Unit)

    @Test
    fun `managed NPCs show to players near them, and leave when they walk away or change worlds`() {
        npcs += shop
        hub.reload().join()

        hub.moved(viewer(100.0))
        hub.moved(viewer(3.0))
        hub.moved(viewer(20.0))
        hub.moved(viewer(3.0, world = "nether"))

        packets.sent shouldContainExactly
            listOf("prepare", "spawn $shopId [§aBedwars, 0 playing on 0]", "look $shopId", "despawn $shopId")
    }

    @Test
    fun `a refresh that cannot load the NPCs keeps the ones shown`() {
        npcs += shop
        hub.reload().join()
        every { queries.npcs("lobby") } returns failedFuture(IllegalStateException("gateway gone"))

        hub.refresh()

        hub.shownIds() shouldContainExactly listOf(shopId)
    }

    @Test
    fun `after a respawn the player's NPCs are sent again, but not their hiding team`() {
        npcs += shop
        hub.reload().join()
        hub.moved(viewer(30.0))
        packets.sent.clear()

        hub.reset(viewer(30.0))

        packets.sent shouldContainExactly listOf("spawn $shopId [§aBedwars, 0 playing on 0]")
        packets.sent.clear()

        hub.reset(viewer(30.0).uuid)

        packets.sent shouldContainExactly listOf("spawn $shopId [§aBedwars, 0 playing on 0]")
    }

    @Test
    fun `an NPC update replaces it for its viewers, and a removal takes it away`() {
        npcs += shop
        hub.reload().join()
        hub.moved(viewer(30.0))
        packets.sent.clear()

        npcs[0] =
            shop
                .toBuilder()
                .setTitle("<red>Bedwars")
                // Shows nothing, so it gets no line of its own.
                .setSubtitle("<gold>")
                .build()
        hub.reload().join()
        npcs.clear()
        hub.reload().join()

        packets.sent shouldContainExactly listOf("despawn $shopId", "spawn $shopId [§cBedwars]", "despawn $shopId")
    }

    @Test
    fun `a right click transfers with the NPC's strategy, once per click`() {
        npcs += shop
        hub.reload().join()
        hub.moved(viewer(3.0))
        val body = 1_500_000_000

        hub.clicked(steve, body, rightClick = true)
        hub.clicked(steve, body, rightClick = true)
        now = now.plusSeconds(1)
        hub.clicked(steve, body, rightClick = false)
        hub.clicked(steve, 42, rightClick = true)

        transfers shouldContainExactly listOf(Triple(steve, "bedwars", SdkRoutingStrategy.MOST_FILLED))
    }

    @Test
    fun `clicks from afar, on an NPC the player was never shown, or after they left do nothing`() {
        npcs += shop
        hub.reload().join()
        val body = 1_500_000_000

        hub.clicked(steve, body, rightClick = true)
        hub.moved(viewer(20.0))
        hub.clicked(steve, body, rightClick = true)
        hub.moved(viewer(3.0, world = "nether"))
        hub.clicked(steve, body, rightClick = true)
        hub.moved(viewer(3.0))
        hub.left(steve)
        hub.reset(steve)
        hub.clicked(steve, body, rightClick = true)

        transfers shouldBe emptyList()
    }

    @Test
    fun `live counts of the click target fill the text`() {
        npcs += shop
        hub.reload().join()
        hub.moved(viewer(3.0))
        hub.start()
        servers +=
            ServerInfo
                .newBuilder()
                .setState(ServerState.SERVER_STATE_RUNNING)
                .setPlayers(7)
                .build()
        servers +=
            ServerInfo
                .newBuilder()
                .setState(ServerState.SERVER_STATE_STARTING)
                .setPlayers(1)
                .build()

        tasks.forEach(Runnable::run)

        packets.sent.takeLast(2) shouldContainExactly listOf("rename §aBedwars", "rename 7 playing on 1")
    }

    @Test
    fun `counts are asked for only where a text shows them and somebody is there to read it`() {
        val plain =
            shop
                .toBuilder()
                .setNpcId("0192d2c1-0000-7000-8000-00000000000b")
                .setSubtitle("Click me")
                .build()
        npcs += plain
        hub.reload().join()
        hub.moved(viewer(3.0))
        hub.start()
        tasks.forEach(Runnable::run)
        verify(exactly = 0) { queries.servers(any()) }

        npcs += shop
        hub.reload().join()
        hub.left(steve)
        tasks.forEach(Runnable::run)
        verify(exactly = 0) { queries.servers(any()) }

        // The first player on an empty server does not wait for the next round.
        val soon = slot<Runnable>()
        every { scheduler.execute(capture(soon)) } answers {}
        hub.moved(viewer(3.0))
        soon.captured.run()
        verify(exactly = 1) { queries.servers("bedwars") }
    }

    @Test
    fun `an edit that makes a text show counts asks for them at once`() {
        npcs += shop.toBuilder().setSubtitle("Click me").build()
        hub.reload().join()
        hub.moved(viewer(3.0))
        val soon = slot<Runnable>()
        every { scheduler.execute(capture(soon)) } answers {}

        npcs[0] = shop
        hub.reload().join()

        soon.captured.run()
        verify(exactly = 1) { queries.servers("bedwars") }
    }

    @Test
    fun `NPCs face players and are found by where players look`() {
        val (yaw, pitch) = NpcHub.facing(NpcLocation("world", 0.0, 64.0, 0.0), NpcLocation("world", 0.0, 64.0, 5.0))
        yaw shouldBe 0f
        pitch shouldBe 0f
        NpcHub.facing(NpcLocation("world", 0.0, 64.0, 0.0), NpcLocation("world", 5.0, 64.0, 0.0)).first shouldBe -90f

        npcs += shop
        hub.reload().join()
        hub.lookedAt(NpcLocation("world", 0.0, 64.0, -4.0, yaw = 0f, pitch = 0f))?.npcId shouldBe shop.npcId
        hub.lookedAt(NpcLocation("world", 0.0, 64.0, -4.0, yaw = 180f, pitch = 0f)) shouldBe null
        hub.findManaged("0000000A") shouldBe shop
    }
}
