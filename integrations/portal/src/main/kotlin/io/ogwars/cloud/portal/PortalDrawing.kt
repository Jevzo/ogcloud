package io.ogwars.cloud.portal

import io.ogwars.cloud.node.core.world.Position
import io.ogwars.cloud.text.PortalKind
import io.ogwars.cloud.text.PortalShape
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/** What stands in a block of the world, as far as portals care. */
sealed interface BlockKind {
    /** Nothing in the way: a portal can be drawn here. */
    data object Open : BlockKind

    data object Solid : BlockKind

    /** Minecraft's own portal block. */
    data class Portal(
        val kind: PortalKind,
    ) : BlockKind
}

/** What one click with the wand did. */
sealed interface Stroke {
    data class Changed(
        val added: Set<BlockPosition> = emptySet(),
        val removed: Set<BlockPosition> = emptySet(),
    ) : Stroke

    /** The crosshair points at no block, or at none of the portal's plane, within reach. */
    data object OutOfReach : Stroke

    data object Blocked : Stroke

    data object TooLarge : Stroke
}

/**
 * A portal an admin paints block by block (D-0361). The first click fixes its plane; from then on the crosshair paints in
 * that plane, also in mid-air. A click on a portal that stands in the world takes all of it.
 */
class PortalDrawing private constructor(
    val world: String,
    private val flat: Boolean,
    private val blockAt: (BlockPosition) -> BlockKind,
    start: PortalSurface?,
) {
    /** An empty drawing: an end portal when [flat], else a nether portal that will face whoever starts it. */
    constructor(world: String, flat: Boolean, blockAt: (BlockPosition) -> BlockKind) : this(world, flat, blockAt, null)

    /** Goes on with a portal that is there already. */
    constructor(portal: PortalSurface, blockAt: (BlockPosition) -> BlockKind) :
        this(portal.world, portal.kind == PortalKind.END, blockAt, portal)

    private var plane: Plane? = start?.let { Plane(it.kind, it.kind.depth(it.corner)) }
    private val painted = start?.blocks.orEmpty().toMutableSet()

    // Where the last stroke ended, for a line to go on from.
    private var last: Cell? = null

    /** What is painted so far; null while that is nothing. */
    val surface: PortalSurface? get() = plane?.takeIf { painted.isNotEmpty() }?.let { painted(it.kind) }

    /**
     * Paints the block that a player at [eye] points at. With [goesOn], as while the button stays down, also those
     * between it and the last one, since a quick turn skips some.
     */
    fun paint(
        eye: Position,
        goesOn: Boolean,
    ): Stroke {
        val ray = Ray(eye)
        val plane = plane ?: return start(ray, eye)
        val target = plane.hit(ray) ?: return Stroke.OutOfReach
        val from = last.takeIf { goesOn } ?: target
        last = target
        val (open, blocked) = from.lineTo(target).map(plane::block).partition { blockAt(it) != BlockKind.Solid }
        val added = open.toSet() - painted
        if (added.isEmpty()) return if (plane.block(target) in blocked) Stroke.Blocked else Stroke.Changed()
        if (!fits(painted + added, plane.kind)) return Stroke.TooLarge
        painted += added
        return Stroke.Changed(added = added)
    }

    /** Takes the block out again that a player at [eye] points at. */
    fun erase(eye: Position): Stroke {
        last = null
        val plane = plane ?: return Stroke.OutOfReach
        val block = plane.hit(Ray(eye))?.let(plane::block) ?: return Stroke.OutOfReach
        return Stroke.Changed(removed = if (painted.remove(block)) setOf(block) else emptySet())
    }

    /** The first click: a portal that stands there, or the open block before whatever the crosshair meets. */
    private fun start(
        ray: Ray,
        eye: Position,
    ): Stroke {
        var before: BlockPosition? = null
        for (block in ray.blocks()) {
            when (val met = blockAt(block)) {
                BlockKind.Open -> {
                    before = block
                }

                is BlockKind.Portal -> {
                    return if ((met.kind == PortalKind.END) == flat) take(block, met.kind) else Stroke.Blocked
                }

                BlockKind.Solid -> {
                    val first = before ?: return Stroke.Blocked
                    val kind = if (flat) PortalKind.END else facing(eye)
                    plane = Plane(kind, kind.depth(first))
                    last = Cell(kind.across(first), kind.along(first))
                    painted += first
                    return Stroke.Changed(added = setOf(first))
                }
            }
        }
        return Stroke.OutOfReach
    }

    private fun take(
        from: BlockPosition,
        kind: PortalKind,
    ): Stroke {
        val plane = Plane(kind, kind.depth(from))
        val found = mutableSetOf(from)
        val open = ArrayDeque(found)
        while (open.isNotEmpty()) {
            val cell = open.removeFirst().let { Cell(kind.across(it), kind.along(it)) }
            cell
                .neighbours()
                .map(plane::block)
                .filter { blockAt(it) == BlockKind.Portal(kind) && found.add(it) }
                .forEach(open::addLast)
            if (!fits(found, kind)) return Stroke.TooLarge
        }
        this.plane = plane
        painted += found
        return Stroke.Changed(added = found)
    }

    private fun painted(kind: PortalKind) = PortalSurface(kind, world, painted.toSet())

    private fun fits(
        blocks: Set<BlockPosition>,
        kind: PortalKind,
    ): Boolean =
        listOf(kind::across, kind::along).all { side ->
            blocks.maxOf { side(it) } - blocks.minOf { side(it) } < PortalShape.MAX_SIDE
        }

    // An upright portal faces the player: whoever looks south or north sees one along x.
    private fun facing(eye: Position): PortalKind {
        val yaw = Math.toRadians(eye.yaw.toDouble())
        return if (abs(cos(yaw)) >= abs(sin(yaw))) PortalKind.NETHER_X else PortalKind.NETHER_Z
    }

    /** A block of the plane by its two free coordinates. */
    private data class Cell(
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

    private class Plane(
        val kind: PortalKind,
        private val depth: Int,
    ) {
        fun block(cell: Cell) = kind.block(cell.across, cell.along, depth)

        /** Where [ray] meets the middle of the plane's blocks, within reach. */
        fun hit(ray: Ray): Cell? {
            val middle = depth + HALF
            val distance =
                when (kind) {
                    PortalKind.NETHER_X -> (middle - ray.z) / ray.dz
                    PortalKind.NETHER_Z -> (middle - ray.x) / ray.dx
                    PortalKind.END -> (middle - ray.y) / ray.dy
                }
            // Not a number when the ray runs along the plane.
            if (!(distance >= 0 && distance <= REACH)) return null
            val block = ray.at(distance)
            return Cell(kind.across(block), kind.along(block))
        }
    }

    private class Ray(
        eye: Position,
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

        /** Every block it runs through within reach, nearest first. */
        fun blocks(): Sequence<BlockPosition> =
            generateSequence(0.0) { it + RAY_STEP }.takeWhile { it <= REACH }.map(::at).distinct()
    }

    private companion object {
        const val REACH = 32.0
        const val RAY_STEP = 0.05
        const val HALF = 0.5
    }
}
