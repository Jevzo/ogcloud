package io.ogwars.cloud.portal

import io.ogwars.cloud.node.core.world.Position
import io.ogwars.cloud.text.PortalKind
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

private const val HALF = 0.5
private const val RAY_STEP = 0.05

/** Where a player at [eye] looks, [reach] blocks far. */
internal class Ray(
    eye: Position,
    val reach: Double,
) {
    private val yaw = Math.toRadians(eye.yaw.toDouble())
    private val pitch = Math.toRadians(eye.pitch.toDouble())
    val x = eye.x
    val y = eye.y
    val z = eye.z
    val dx = -sin(yaw) * cos(pitch)
    val dy = -sin(pitch)
    val dz = cos(yaw) * cos(pitch)

    fun at(distance: Double) =
        BlockPosition(
            floor(x + dx * distance).toInt(),
            floor(y + dy * distance).toInt(),
            floor(z + dz * distance).toInt(),
        )

    /** Every block it runs through, nearest first. */
    fun blocks(): Sequence<BlockPosition> =
        generateSequence(0.0) { it + RAY_STEP }.takeWhile { it <= reach }.map(::at).distinct()
}

/** The plane a portal of this [kind] lies in. */
internal class Plane(
    val kind: PortalKind,
    private val depth: Int,
) {
    fun block(cell: Cell) = kind.block(cell.across, cell.along, depth)

    /** How far away [ray] meets the middle of the plane's blocks; null when it never does within its reach. */
    fun distance(ray: Ray): Double? {
        val middle = depth + HALF
        val distance =
            when (kind) {
                PortalKind.NETHER_X -> (middle - ray.z) / ray.dz
                PortalKind.NETHER_Z -> (middle - ray.x) / ray.dx
                PortalKind.END -> (middle - ray.y) / ray.dy
            }
        // Not a number when the ray runs along the plane.
        return distance.takeIf { it >= 0 && it <= ray.reach }
    }

    fun hit(ray: Ray): Cell? = distance(ray)?.let { kind.cell(ray.at(it)) }
}

/** A block of a portal's plane by its two free coordinates. */
internal data class Cell(
    val across: Int,
    val along: Int,
) {
    fun neighbours() =
        listOf(
            copy(across = across - 1),
            copy(across = across + 1),
            copy(along = along - 1),
            copy(along = along + 1),
        )

    fun lineTo(end: Cell): List<Cell> {
        val steps = max(abs(end.across - across), abs(end.along - along))
        return (0..steps).map { step ->
            val part = if (steps == 0) 0.0 else step.toDouble() / steps
            Cell(
                across + ((end.across - across) * part).roundToInt(),
                along + ((end.along - along) * part).roundToInt(),
            )
        }
    }
}

internal fun PortalKind.cell(block: BlockPosition) = Cell(across(block), along(block))
