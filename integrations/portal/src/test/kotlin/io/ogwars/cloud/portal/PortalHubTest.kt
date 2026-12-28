package io.ogwars.cloud.portal

import io.ogwars.cloud.contracts.node.v1.Portal
import io.ogwars.cloud.contracts.node.v1.PortalTarget
import io.ogwars.cloud.node.core.query.NodeQueries
import io.ogwars.cloud.node.core.world.PlayerPlaces
import io.ogwars.cloud.node.core.world.Position
import io.ogwars.cloud.text.PortalKind
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CompletableFuture.completedFuture
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture

/** Notes what each player was shown; their connection is their name. */
class NotedBlocks : PortalBlocks<String> {
    val sent = mutableListOf<String>()

    override fun draw(
        connection: String,
        surface: PortalSurface,
    ) {
        sent += "$connection sees ${surface.kind} ${surface.blocks.size}"
    }

    override fun restore(
        connection: String,
        world: String,
        blocks: Set<BlockPosition>,
    ) {
        sent += "$connection sees $world again at ${blocks.size}"
    }
}

/** One end of a test's threads and time: what is scheduled waits until the test runs it. */
class Later {
    val rounds = mutableListOf<Runnable>()
    val once = mutableListOf<Runnable>()
    var now: Instant = Instant.parse("2026-12-28T18:00:00Z")
    val clock =
        object : Clock() {
            override fun getZone(): ZoneId = ZoneOffset.UTC

            override fun withZone(zone: ZoneId?) = this

            override fun instant() = now
        }
    val scheduler =
        mockk<ScheduledExecutorService> {
            val task = slot<Runnable>()
            every { scheduleAtFixedRate(capture(task), any(), any(), any()) } answers {
                rounds += task.captured
                mockk<ScheduledFuture<*>>()
            }
            every { schedule(capture(task), any(), any()) } answers {
                once += task.captured
                mockk<ScheduledFuture<*>>()
            }
        }

    fun runOnce() = once.toList().also { once.clear() }.forEach(Runnable::run)
}

/** A nether portal, three wide and three high, from x 0 to 2 at z 10, on a floor at y 64. */
internal fun gate(
    id: String = "gate-id",
    name: String = "gate",
    z: Int = 10,
    kind: PortalKind = PortalKind.NETHER_X,
): Portal {
    val blocks = (0..2).flatMap { across -> (0..2).map { across to it } }
    val surface =
        PortalSurface(
            kind,
            WORLD,
            blocks
                .map { (a, b) ->
                    if (kind ==
                        PortalKind.END
                    ) {
                        BlockPosition(a, 63, z + b)
                    } else {
                        BlockPosition(a, 64 + b, z)
                    }
                }.toSet(),
        )
    return Portal
        .newBuilder()
        .setPortalId(id)
        .setGroupId("lobby")
        .setName(name)
        .setPlace(surface.toPlace())
        .setTarget(PortalTarget.newBuilder().setGroupId("bedwars"))
        .build()
}

internal const val WORLD = "world"

class PortalHubTest {
    private val blocks = NotedBlocks()
    private val later = Later()
    private val portals = mutableListOf(gate())
    private val queries =
        mockk<NodeQueries> {
            every { this@mockk.portals("lobby") } answers
                { completedFuture(portals.toList()) }
        }
    private val transfers = mutableListOf<Pair<UUID, String>>()
    private val backs = mutableListOf<Position>()
    private val places =
        object : PlayerPlaces {
            override fun position(player: UUID): Position? = null

            override fun teleport(
                player: UUID,
                to: Position,
            ): Boolean {
                backs += to
                put(to)
                return true
            }
        }
    private val hub: PortalHub<String> =
        PortalHub(
            blocks,
            queries,
            "lobby",
            places,
            { player, group, _ -> transfers += player to group },
            later.scheduler,
            later.clock,
        )
    private val steve = UUID.randomUUID()

    init {
        hub.reload().join()
    }

    private fun steps(
        to: Position,
        onGround: Boolean = true,
    ): Unit = hub.moved(PortalViewer(steve, to, onGround, "steve"))

    /** Whatever put them there reports it before their next step. */
    private fun put(to: Position): Unit = hub.teleported(PortalViewer(steve, to, onGround = false, "steve"))

    private fun at(
        z: Double,
        x: Double = 1.5,
        y: Double = 64.0,
    ) = Position(WORLD, x, y, z, 0f, 0f)

    @Test
    fun `a portal is drawn once somebody comes near, and again every round`() {
        hub.start()

        steps(at(-200.0))
        blocks.sent.shouldBeEmpty()

        steps(at(-80.0))
        steps(at(-79.0))
        blocks.sent.shouldContainExactly("steve sees NETHER_X 9")

        later.rounds.single().run()
        blocks.sent.size shouldBe 2
    }

    @Test
    fun `whoever walks in goes to its group, once, and stands before it again`() {
        steps(at(9.4))
        steps(at(9.5))
        steps(at(9.6))
        steps(at(10.1))

        transfers.shouldContainExactly(steve to "bedwars")
        // The last place that is sure to have carried them.
        backs.shouldContainExactly(at(9.4))
    }

    @Test
    fun `a fast player does not pass through between two looks`() {
        steps(at(7.0))
        steps(at(14.0))

        transfers.size shouldBe 1
    }

    @Test
    fun `whoever still walks is put back each time, but asked for again only after a while`() {
        steps(at(9.0))
        steps(at(10.1))

        steps(at(10.2))
        backs.shouldContainExactly(at(9.0), at(9.0))
        transfers.size shouldBe 1

        later.now += Duration.ofSeconds(3)
        steps(at(10.3))
        transfers.size shouldBe 2
    }

    @Test
    fun `whoever comes to stand in a portal is not taken before they left it once`() {
        steps(at(10.4))
        steps(at(10.5))
        transfers.shouldBeEmpty()

        steps(at(12.0))
        steps(at(10.5))
        transfers.size shouldBe 1
    }

    @Test
    fun `a teleport into a portal or past one is no walk`() {
        steps(at(-30.0))
        steps(at(10.5))
        steps(at(40.0))

        transfers.shouldBeEmpty()
    }

    @Test
    fun `a teleport past a portal is no walk, however short`() {
        steps(at(8.0))
        put(at(12.0))
        transfers.shouldBeEmpty()

        steps(at(10.5))
        transfers.size shouldBe 1
    }

    @Test
    fun `whoever comes back to life past a portal did not walk there, and sees everything anew`() {
        val painted = gate(z = 20, kind = PortalKind.END).surface()
        steps(at(7.0))
        hub.drafts(
            steve,
            object : PortalDraft {
                override val replaces = null
                override val surface = painted
            },
        )
        blocks.sent.clear()

        hub.respawned(PortalViewer(steve, at(14.0), true, "steve"))

        transfers.shouldBeEmpty()
        blocks.sent.distinct().shouldContainExactly("steve sees NETHER_X 9", "steve sees END 9")
        steps(at(10.5))
        transfers.shouldBeEmpty()
    }

    @Test
    fun `whoever falls into one in the ground stands at its edge again, not above it`() {
        portals[0] = gate(kind = PortalKind.END)
        hub.reload().join()

        walksOn(ticks = 60) { it }

        transfers.size shouldBe 1
    }

    @Test
    fun `so does whoever plays on a server that hears of the ground one step late, as Bukkit's`() {
        portals[0] = gate(kind = PortalKind.END)
        hub.reload().join()

        var heard = true
        walksOn(ticks = 60) { stands -> heard.also { heard = stands } }

        transfers.size shouldBe 1
    }

    /**
     * Somebody walks towards the portal in the ground and never lets go of the key. As in the game, each tick looks for the
     * floor first and steps ahead then, so they are said to stand on it one step past the edge.
     */
    private fun walksOn(
        ticks: Int,
        said: (Boolean) -> Boolean,
    ) {
        var (z, y, falls) = Triple(8.9, FLOOR, 0.0)
        steps(at(z))
        repeat(ticks) {
            val stands = z - HALF_BODY < EDGE && y == FLOOR
            falls = if (stands) 0.0 else (falls + GRAVITY) * DRAG
            y -= falls
            z += STRIDE
            val puts = backs.size
            steps(at(z, y = y), said(stands))
            if (backs.size > puts) {
                with(backs.last()) {
                    (this.z - HALF_BODY < EDGE) shouldBe true
                    this.y shouldBe FLOOR
                    z = this.z
                    y = this.y
                }
                falls = 0.0
            }
            // They never get below what is drawn.
            (y > FLOOR - 1) shouldBe true
        }
        (backs.size > 1) shouldBe true
    }

    @Test
    fun `a portal that goes gives back what was there, but for the blocks another one fills`() {
        steps(at(0.0))
        portals[0] =
            gate(id = "other", name = "other").let { it.toBuilder().setPlace(it.place.toBuilder().setX(1)).build() }

        hub.reload().join()

        blocks.sent.shouldContainExactly(
            "steve sees NETHER_X 9",
            "steve sees world again at 3",
            "steve sees NETHER_X 9",
        )
    }

    @Test
    fun `a new name or target draws nothing and gives nothing back`() {
        steps(at(0.0))
        portals[0] = portals[0].toBuilder().setName("door").build()

        hub.reload().join()

        blocks.sent.size shouldBe 1
        hub.find("DOOR")?.record?.name shouldBe "door"
    }

    @Test
    fun `nobody is taken by a portal that is put where they stand`() {
        portals.clear()
        hub.reload().join()
        steps(at(10.5))
        portals += gate()

        hub.reload().join()
        steps(at(10.6))

        transfers.shouldBeEmpty()
    }

    @Test
    fun `after a click the portals go out once more`() {
        steps(at(8.0))

        hub.clicked(steve)
        hub.clicked(steve)
        later.once.size shouldBe 1
        later.runOnce()

        blocks.sent.size shouldBe 2
        hub.clicked(UUID.randomUUID())
        later.once.shouldBeEmpty()
    }

    @Test
    fun `a click far from every portal sends nothing, since the server answers with what lies in reach`() {
        steps(at(-20.0))
        blocks.sent.clear()

        hub.clicked(steve)
        later.runOnce()

        blocks.sent.shouldBeEmpty()
    }

    @Test
    fun `the game finds a body in the whole block of a portal, not only in its thin surface`() {
        hub.reaches(at(10.95)) shouldBe true
        hub.reaches(at(10.5, y = 62.5)) shouldBe true
        hub.reaches(at(14.0)) shouldBe false
        hub.reaches(at(10.5).copy(world = "world_nether")) shouldBe false
    }

    @Test
    fun `coming back from another world draws the portals anew`() {
        steps(at(0.0))
        steps(at(0.0).copy(world = "world_nether"))
        steps(at(0.0))

        blocks.sent.size shouldBe 2
    }

    @Test
    fun `it knows its blocks, and the portal somebody looks at`() {
        portals += gate(id = "behind", name = "behind", z = 20)
        hub.reload().join()

        hub.fills(WORLD, BlockPosition(0, 64, 10)) shouldBe true
        hub.fills(WORLD, BlockPosition(3, 64, 10)) shouldBe false
        hub.fills("world_nether", BlockPosition(0, 64, 10)) shouldBe false
        hub.lookedAt(at(0.0).eyes())?.record?.name shouldBe "gate"
        hub.lookedAt(at(15.0).eyes())?.record?.name shouldBe "behind"
        hub.lookedAt(at(0.0).copy(yaw = 180f)) shouldBe null
    }

    private companion object {
        const val FLOOR = 64.0

        /** Where the floor ends and the portal in the ground begins. */
        const val EDGE = 10.0
        const val HALF_BODY = 0.3
        const val STRIDE = 0.28
        const val GRAVITY = 0.08
        const val DRAG = 0.98
    }
}
