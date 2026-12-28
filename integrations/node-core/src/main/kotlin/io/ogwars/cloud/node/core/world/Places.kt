package io.ogwars.cloud.node.core.world

import io.ogwars.cloud.contracts.node.v1.Location
import java.util.UUID

/** Where a player or a thing stands and looks. */
data class Position(
    val world: String,
    val x: Double,
    val y: Double,
    val z: Double,
    val yaw: Float = 0f,
    val pitch: Float = 0f,
) {
    fun distanceSquared(other: Position): Double {
        val dx = x - other.x
        val dy = y - other.y
        val dz = z - other.z
        return dx * dx + dy * dy + dz * dz
    }

    /** The eyes of a player who stands here. */
    fun eyes(): Position = copy(y = y + EYE_HEIGHT)

    fun toProto(): Location =
        Location
            .newBuilder()
            .setWorld(world)
            .setX(x)
            .setY(y)
            .setZ(z)
            .setYaw(yaw)
            .setPitch(pitch)
            .build()

    private companion object {
        const val EYE_HEIGHT = 1.62
    }
}

fun Location.toPosition() = Position(world, x, y, z, yaw, pitch)

/** Where players stand and how they move, from the platform. */
interface PlayerPlaces {
    fun position(player: UUID): Position?

    /** False when the player or the position's world is not on this server. */
    fun teleport(
        player: UUID,
        to: Position,
    ): Boolean
}
