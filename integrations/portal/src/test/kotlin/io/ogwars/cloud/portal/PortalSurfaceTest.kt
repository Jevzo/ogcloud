package io.ogwars.cloud.portal

import io.ogwars.cloud.node.core.world.Position
import io.ogwars.cloud.text.PortalKind
import io.ogwars.cloud.text.PortalShape
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

class PortalSurfaceTest {
    private val hook = PortalShape(listOf("##", "#.", "#."))
    private val round = PortalShape(listOf(".##.", "####", "####", ".##."))

    @Test
    fun `an upright shape reads from the top, a flat one from the north`() {
        hook.surface(PortalKind.NETHER_X, WORLD, BlockPosition(10, 64, 5))!!.blocks shouldBe
            setOf(at(10, 64, 5), at(10, 65, 5), at(10, 66, 5), at(11, 66, 5))
        hook.surface(PortalKind.NETHER_Z, WORLD, BlockPosition(10, 64, 5))!!.blocks shouldBe
            setOf(at(10, 64, 5), at(10, 65, 5), at(10, 66, 5), at(10, 66, 6))
        hook.surface(PortalKind.END, WORLD, BlockPosition(10, 64, 5))!!.blocks shouldBe
            setOf(at(10, 64, 5), at(11, 64, 5), at(10, 64, 6), at(10, 64, 7))
    }

    @ParameterizedTest
    @EnumSource(PortalKind::class)
    fun `a surface gives back the corner and the shape it was read from`(kind: PortalKind) {
        val corner = BlockPosition(-3, 70, -9)

        val surface = round.surface(kind, WORLD, corner).shouldNotBeNull()

        surface.corner shouldBe corner
        surface.shape shouldBe round
        surface.blocks.size shouldBe 12
    }

    @Test
    fun `a stored shape without a block has no surface`() {
        PortalShape(listOf("..")).surface(PortalKind.END, WORLD, at(0, 0, 0)).shouldBeNull()
    }

    @Test
    fun `walking into an upright portal touches it, standing in front or beside does not`() {
        val portal = round.surface(PortalKind.NETHER_X, WORLD, BlockPosition(0, 64, 5)).shouldNotBeNull()

        portal.touchedAt(feet(2.0, 64.0, 5.5)) shouldBe true
        portal.touchedAt(feet(2.0, 64.0, 4.9)) shouldBe false
        portal.touchedBetween(feet(2.0, 64.0, 4.5), feet(2.0, 64.0, 5.2)) shouldBe true
        // Past its side.
        portal.touchedBetween(feet(-1.0, 64.0, 4.0), feet(-1.0, 64.0, 7.0)) shouldBe false
        // Only the head reaches the round corner's row above, whose first block is missing.
        portal.touchedAt(feet(0.5, 64.0, 5.5)) shouldBe true
        portal.touchedAt(feet(0.5, 67.0, 5.5)) shouldBe false
        portal.touchedAt(feet(2.0, 64.0, 5.5).copy(world = "world_nether")) shouldBe false
    }

    @Test
    fun `nobody runs, falls or flies through a portal unseen`() {
        val gate = PortalShape(listOf("#")).surface(PortalKind.NETHER_Z, WORLD, BlockPosition(5, 64, 0))!!
        val well = PortalShape(listOf("#")).surface(PortalKind.END, WORLD, BlockPosition(0, 60, 0))!!

        listOf(0.31, 0.9, 3.3, 9.7).forEach { speed ->
            val steps = generateSequence(1.0) { it + speed }.takeWhile { it < 12 + speed }.toList()
            steps.zipWithNext().count { (from, to) ->
                gate.touchedBetween(feet(from, 64.0, 0.5), feet(to, 64.0, 0.5))
            } shouldBeAtLeast 1
            steps.zipWithNext().count { (from, to) ->
                well.touchedBetween(feet(0.5, 67 - from, 0.5), feet(0.5, 67 - to, 0.5))
            } shouldBeAtLeast 1
        }
    }

    @Test
    fun `standing on the rim of an end portal is not in it`() {
        val well = PortalShape(listOf("##", "##")).surface(PortalKind.END, WORLD, BlockPosition(0, 60, 0))!!

        well.touchedAt(feet(1.0, 61.0, 1.0)) shouldBe false
        well.touchedAt(feet(1.0, 60.7, 1.0)) shouldBe true
        well.touchedAt(feet(-0.5, 60.7, 1.0)) shouldBe false
    }

    @Test
    fun `its center is where a teleport leads`() {
        round.surface(PortalKind.NETHER_X, WORLD, BlockPosition(0, 64, 5))!!.center shouldBe
            Position(WORLD, 2.0, 66.0, 5.5)
    }

    @Test
    fun `any set of blocks in one plane reads back row by row`() {
        PortalSurface(PortalKind.NETHER_Z, WORLD, setOf(at(3, 10, 7), at(3, 11, 8))).shape.rows shouldContainExactly
            listOf(".#", "#.")
    }

    private infix fun Int.shouldBeAtLeast(least: Int) = (this >= least) shouldBe true

    private fun at(
        x: Int,
        y: Int,
        z: Int,
    ) = BlockPosition(x, y, z)

    private fun feet(
        x: Double,
        y: Double,
        z: Double,
    ) = Position(WORLD, x, y, z)

    private companion object {
        const val WORLD = "world"
    }
}
