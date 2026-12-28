package io.ogwars.cloud.portal

import io.ogwars.cloud.node.core.world.Position
import io.ogwars.cloud.text.PortalKind
import io.ogwars.cloud.text.PortalShape
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** An admin stands at the origin on ground that ends at y 63 and draws around a wall of blocks at z 10. */
class PortalDrawingTest {
    private val world = mutableMapOf<BlockPosition, BlockKind>()
    private val drawing = PortalDrawing(WORLD, flat = false, ::blockAt)

    private fun blockAt(at: BlockPosition): BlockKind =
        world[at] ?: if (at.y < GROUND || at.z == WALL) BlockKind.Solid else BlockKind.Open

    @Test
    fun `the first click sets the open block before the wall, and the portal faces the admin`() {
        drawing.paint(lookingAt(2.5, 66.5, 10.5), goesOn = false) shouldBe
            Stroke.Changed(added = setOf(BlockPosition(2, 66, 9)))

        drawing.surface.shouldNotBeNull().kind shouldBe PortalKind.NETHER_X
    }

    @Test
    fun `an admin who looks east gets a portal along z`() {
        world[BlockPosition(8, 65, 0)] = BlockKind.Solid

        drawing.paint(lookingAt(8.0, 65.5, 0.5), goesOn = false)

        drawing.surface.shouldNotBeNull().let { it.kind to it.corner } shouldBe
            (PortalKind.NETHER_Z to BlockPosition(7, 65, 0))
    }

    @Test
    fun `from then on the crosshair paints in that plane, in mid-air too, and nowhere else`() {
        start()

        drawing.paint(lookingAt(-3.5, 80.5, 9.5), goesOn = false) shouldBe
            Stroke.Changed(added = setOf(BlockPosition(-4, 80, 9)))
        // Away from the plane, beyond the reach, and into the ground.
        drawing.paint(EYE.copy(yaw = 180f), goesOn = false) shouldBe Stroke.OutOfReach
        drawing.paint(lookingAt(60.5, 66.5, 9.5), goesOn = false) shouldBe Stroke.OutOfReach
        drawing.paint(lookingAt(0.5, 62.5, 9.5), goesOn = false) shouldBe Stroke.Blocked
        drawing.surface
            .shouldNotBeNull()
            .blocks.size shouldBe 2
    }

    @Test
    fun `holding the button paints a line without gaps, and leaves out what is solid`() {
        start()
        world[BlockPosition(5, 66, 9)] = BlockKind.Solid

        drawing.paint(lookingAt(8.5, 66.5, 9.5), goesOn = true) shouldBe
            Stroke.Changed(added = listOf(3, 4, 6, 7, 8).map { BlockPosition(it, 66, 9) }.toSet())
        // A new press starts anew.
        drawing.paint(lookingAt(2.5, 70.5, 9.5), goesOn = false) shouldBe
            Stroke.Changed(added = setOf(BlockPosition(2, 70, 9)))
    }

    @Test
    fun `a circle drawn in one turn is a round portal`() {
        start(x = 0.5, y = 66.5)
        (0..40).map { it / 40.0 * 2 * Math.PI }.forEachIndexed { step, angle ->
            drawing.paint(lookingAt(0.5 + 5 * sin(angle), 70.5 - 4 * cos(angle), 9.5), goesOn = step > 0)
        }

        val rows =
            drawing.surface
                .shouldNotBeNull()
                .shape.rows
        rows.size shouldBe 9
        rows.map { it.length }.distinct() shouldBe listOf(11)
        rows shouldBe rows.reversed()
    }

    @Test
    fun `a left click takes a block out again`() {
        start()
        drawing.paint(lookingAt(3.5, 66.5, 9.5), goesOn = false)

        drawing.erase(lookingAt(2.5, 66.5, 9.5)) shouldBe Stroke.Changed(removed = setOf(BlockPosition(2, 66, 9)))
        drawing.erase(lookingAt(2.5, 66.5, 9.5)) shouldBe Stroke.Changed()
        drawing.erase(lookingAt(3.5, 66.5, 9.5))

        drawing.surface.shouldBeNull()
        // The plane stays, so the next click goes on in it.
        drawing.paint(lookingAt(2.5, 80.5, 9.5), goesOn = false).shouldBeInstanceOf<Stroke.Changed>()
    }

    @Test
    fun `a portal that stands in the world is taken whole, and only by a wand of its kind`() {
        val standing =
            PortalShape(
                listOf("##", "##", "##"),
            ).surface(PortalKind.NETHER_X, WORLD, BlockPosition(1, 64, 6))!!
        standing.blocks.forEach { world[it] = BlockKind.Portal(PortalKind.NETHER_X) }
        // Another one beyond a gap.
        world[BlockPosition(4, 64, 6)] = BlockKind.Portal(PortalKind.NETHER_X)

        PortalDrawing(WORLD, flat = true, ::blockAt).paint(lookingAt(1.5, 65.5, 6.5), goesOn = false) shouldBe
            Stroke.Blocked
        drawing.paint(lookingAt(1.5, 65.5, 6.5), goesOn = false) shouldBe Stroke.Changed(added = standing.blocks)
        drawing.surface.shouldNotBeNull().shape shouldBe standing.shape
    }

    @Test
    fun `an end portal lies flat where it starts`() {
        val well = PortalDrawing(WORLD, flat = true, ::blockAt)

        well.paint(lookingAt(3.5, 63.9, 4.5), goesOn = false) shouldBe
            Stroke.Changed(added = setOf(BlockPosition(3, 64, 4)))
        well.paint(lookingAt(5.5, 64.5, 6.5), goesOn = false) shouldBe
            Stroke.Changed(added = setOf(BlockPosition(5, 64, 6)))

        well.surface.shouldNotBeNull().shape shouldBe PortalShape(listOf("#..", "...", "..#"))
    }

    @Test
    fun `a portal stops at 64 blocks a side`() {
        val row = PortalShape(listOf("#".repeat(64))).surface(PortalKind.NETHER_X, WORLD, BlockPosition(-62, 66, 9))!!
        val long = PortalDrawing(row, ::blockAt)

        long.paint(lookingAt(2.5, 66.5, 9.5), goesOn = false) shouldBe Stroke.TooLarge
        long.paint(lookingAt(1.5, 67.5, 9.5), goesOn = false).shouldBeInstanceOf<Stroke.Changed>()
        long.surface
            .shouldNotBeNull()
            .blocks.size shouldBe 65
    }

    @Test
    fun `a click at nothing starts nothing`() {
        drawing.paint(EYE.copy(pitch = -90f), goesOn = false) shouldBe Stroke.OutOfReach
        drawing.erase(lookingAt(2.5, 66.5, 10.5)) shouldBe Stroke.OutOfReach
        drawing.surface.shouldBeNull()
    }

    private fun start(
        x: Double = 2.5,
        y: Double = 66.5,
    ) = drawing.paint(lookingAt(x, y, 9.99), goesOn = false)

    private fun lookingAt(
        x: Double,
        y: Double,
        z: Double,
    ): Position {
        val (dx, dy, dz) = Triple(x - EYE.x, y - EYE.y, z - EYE.z)
        val yaw = Math.toDegrees(atan2(-dx, dz)).toFloat()
        val pitch = Math.toDegrees(-atan2(dy, sqrt(dx * dx + dz * dz))).toFloat()
        return EYE.copy(yaw = yaw, pitch = pitch)
    }

    private companion object {
        const val WORLD = "world"
        const val GROUND = 64
        const val WALL = 10
        val EYE = Position(WORLD, 0.5, 65.62, 0.5)
    }
}
