package io.ogwars.cloud.portal

import io.ogwars.cloud.node.core.world.Position
import io.ogwars.cloud.text.PortalKind
import io.ogwars.cloud.text.PortalShape
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

data class BlockPosition(
    val x: Int,
    val y: Int,
    val z: Int,
)

/** The blocks that [range] reaches into along one axis. */
internal fun blocksOf(range: ClosedFloatingPointRange<Double>): IntRange =
    floor(range.start).toInt()..<ceil(range.endInclusive).toInt()

/** The coordinate that counts along a row of the shape. */
internal fun PortalKind.across(block: BlockPosition): Int = if (this == PortalKind.NETHER_Z) block.z else block.x

/** The coordinate that counts from row to row. */
internal fun PortalKind.along(block: BlockPosition): Int = if (this == PortalKind.END) block.z else block.y

/** The coordinate all blocks of a portal share. */
internal fun PortalKind.depth(block: BlockPosition): Int =
    when (this) {
        PortalKind.NETHER_X -> block.z
        PortalKind.NETHER_Z -> block.x
        PortalKind.END -> block.y
    }

internal fun PortalKind.block(
    across: Int,
    along: Int,
    depth: Int,
): BlockPosition =
    when (this) {
        PortalKind.NETHER_X -> BlockPosition(across, along, depth)
        PortalKind.NETHER_Z -> BlockPosition(depth, along, across)
        PortalKind.END -> BlockPosition(across, depth, along)
    }

/** A portal's blocks in a world, all in one plane. */
class PortalSurface(
    val kind: PortalKind,
    val world: String,
    val blocks: Set<BlockPosition>,
) {
    init {
        require(blocks.isNotEmpty()) { "A portal has at least one block" }
    }

    private val across = blocks.minOf(kind::across)..blocks.maxOf(kind::across)
    private val along = blocks.minOf(kind::along)..blocks.maxOf(kind::along)
    private val depth = kind.depth(blocks.first())

    /** Its lowest coordinates, which its record names beside the [shape]. */
    val corner: BlockPosition = kind.block(across.first, along.first, depth)

    // Seen from the front: the top row first, or on the ground the northernmost, as on a map.
    val shape: PortalShape =
        PortalShape(
            (if (kind == PortalKind.END) along.toList() else along.reversed()).map { row ->
                across
                    .map { if (kind.block(it, row, depth) in blocks) PortalShape.BLOCK else PortalShape.NONE }
                    .joinToString("")
            },
        )

    private val far: BlockPosition = kind.block(across.last, along.last, depth)

    val center: Position
        get() =
            Position(
                world,
                (corner.x + far.x + 1) / 2.0,
                (corner.y + far.y + 1) / 2.0,
                (corner.z + far.z + 1) / 2.0,
            )

    /** Whether its nearest edge is at most [blocks] from [at]. */
    fun isWithin(
        blocks: Double,
        at: Position,
    ): Boolean {
        fun gap(
            from: Int,
            to: Int,
            value: Double,
        ) = max(max(from - value, value - (to + 1)), 0.0)
        val gaps = Position(world, gap(corner.x, far.x, at.x), gap(corner.y, far.y, at.y), gap(corner.z, far.z, at.z))
        return at.world == world && gaps.distanceSquared(Position(world, 0.0, 0.0, 0.0)) <= blocks * blocks
    }

    /** Before its middle, or beside one that lies in the ground, facing it from the side that is nearer to [from]. */
    fun before(from: Position?): Position {
        val near = from?.takeIf { it.world == world } ?: Position(world, far.x + AWAY, 0.0, far.z + AWAY)
        val (south, east) = (near.z >= center.z) to (near.x >= center.x)
        return when (kind) {
            PortalKind.NETHER_X -> {
                val z = if (south) center.z + AWAY else center.z - AWAY
                center.copy(y = corner.y.toDouble(), z = z, yaw = if (south) NORTH else SOUTH)
            }

            PortalKind.NETHER_Z -> {
                val x = if (east) center.x + AWAY else center.x - AWAY
                center.copy(x = x, y = corner.y.toDouble(), yaw = if (east) WEST else EAST)
            }

            PortalKind.END -> {
                val z = if (south) along.last + AWAY else along.first + 1 - AWAY
                center.copy(y = corner.y + 1.0, z = z, yaw = if (south) NORTH else SOUTH)
            }
        }
    }

    /** How far away a player at [eye] looks at it, up to [reach] blocks; null when they look past it. */
    fun lookedAt(
        eye: Position,
        reach: Double,
    ): Double? {
        if (eye.world != world) return null
        val ray = Ray(eye, reach)
        return Plane(kind, depth).distance(ray)?.takeIf { ray.at(it) in blocks }
    }

    /** Whether a player's body touches the surface somewhere on the way [from] one place [to] the next. */
    fun touchedBetween(
        from: Position,
        to: Position,
    ): Boolean {
        if (from.world != world || to.world != world) return false
        val length = max(max(abs(to.x - from.x), abs(to.y - from.y)), abs(to.z - from.z))
        val steps = max(1, ceil(length / STEP).toInt())
        return (0..steps).any { step ->
            val part = step.toDouble() / steps
            touched(from.x + (to.x - from.x) * part, from.y + (to.y - from.y) * part, from.z + (to.z - from.z) * part)
        }
    }

    fun touchedAt(at: Position): Boolean = touchedBetween(at, at)

    private fun touched(
        x: Double,
        y: Double,
        z: Double,
    ): Boolean {
        val body = Body(x, y, z)
        return blocksOf(body.x).any { blockX ->
            blocksOf(body.y).any { blockY ->
                blocksOf(body.z).any { blockZ ->
                    val block = BlockPosition(blockX, blockY, blockZ)
                    block in blocks && meets(body, block)
                }
            }
        }
    }

    // The portal itself is thinner than its block, as the game draws it.
    private fun meets(
        body: Body,
        block: BlockPosition,
    ): Boolean =
        when (kind) {
            PortalKind.NETHER_X -> overlap(body.z, block.z + UPRIGHT.start, block.z + UPRIGHT.endInclusive)
            PortalKind.NETHER_Z -> overlap(body.x, block.x + UPRIGHT.start, block.x + UPRIGHT.endInclusive)
            PortalKind.END -> overlap(body.y, block.y + FLAT.start, block.y + FLAT.endInclusive)
        }

    /** The space a player's body takes when their feet are at a place. */
    private class Body(
        x: Double,
        y: Double,
        z: Double,
    ) {
        val x = x - HALF_WIDTH..x + HALF_WIDTH
        val y = y..y + HEIGHT
        val z = z - HALF_WIDTH..z + HALF_WIDTH
    }

    private companion object {
        const val AWAY = 2.0
        const val NORTH = 180f
        const val SOUTH = 0f
        const val WEST = 90f
        const val EAST = -90f
        const val HALF_WIDTH = 0.3
        const val HEIGHT = 1.8

        // Less than a body is wide, so nobody slips through between two looks, however fast.
        const val STEP = 0.4
        val UPRIGHT = 0.375..0.625
        val FLAT = 0.375..0.75

        fun overlap(
            body: ClosedFloatingPointRange<Double>,
            from: Double,
            to: Double,
        ): Boolean = body.start < to && body.endInclusive > from
    }
}

/** The surface a record describes, or null when its shape has no block, which no saved one lacks. */
fun PortalShape.surface(
    kind: PortalKind,
    world: String,
    corner: BlockPosition,
): PortalSurface? {
    val (across, along, depth) = Triple(kind.across(corner), kind.along(corner), kind.depth(corner))
    val blocks =
        rows.flatMapIndexed { index, row ->
            val line = if (kind == PortalKind.END) index else rows.lastIndex - index
            row.indices.filter { row[it] == PortalShape.BLOCK }.map { kind.block(across + it, along + line, depth) }
        }
    return blocks.takeIf { it.isNotEmpty() }?.let { PortalSurface(kind, world, it.toSet()) }
}
