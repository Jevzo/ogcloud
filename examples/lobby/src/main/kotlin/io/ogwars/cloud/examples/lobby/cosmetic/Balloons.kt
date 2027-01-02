package io.ogwars.cloud.examples.lobby.cosmetic

import org.bukkit.Location
import org.bukkit.entity.ArmorStand
import org.bukkit.entity.Player
import org.bukkit.entity.Rabbit
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import java.util.UUID
import kotlin.math.sin

/** Items that float above their owner's shoulder, held by a lead. */
internal class Balloons(
    private val companions: Companions,
) {
    private val flying = mutableMapOf<UUID, Balloon>()

    fun give(
        player: Player,
        item: ItemStack,
    ) {
        take(player.uniqueId)
        flying[player.uniqueId] = launch(player, item)
    }

    fun take(player: UUID) {
        flying.remove(player)?.let { balloon -> balloon.parts.forEach { companions.remove(player, it) } }
    }

    /** Every other tick. */
    fun float(
        players: Collection<Player>,
        tick: Int,
    ) = players.forEach { player ->
        val balloon = flying[player.uniqueId] ?: return@forEach
        if (balloon.parts.all { it.isValid && it.world == player.world }) {
            val at = above(player, tick)
            balloon.knot.teleport(at)
            if (!balloon.knot.isLeashed) balloon.knot.setLeashHolder(player)
            balloon.stand.teleport(at.subtract(0.0, HEAD, 0.0))
        } else {
            // Their chunk was left behind, as after a teleport across the map.
            give(player, balloon.item)
        }
    }

    private fun launch(
        player: Player,
        item: ItemStack,
    ): Balloon {
        val at = above(player, 0)
        // A lead needs a creature at its end; nobody sees this one.
        val knot =
            companions.add(player, at, Rabbit::class.java) {
                it.isInvisible = true
                it.setAI(false)
                it.setGravity(false)
                it.isCollidable = false
            }
        knot.setLeashHolder(player)
        // Clients from long before item displays show armour stands just as well.
        val stand =
            companions.add(player, at.clone().subtract(0.0, HEAD, 0.0), ArmorStand::class.java) {
                it.isInvisible = true
                it.isMarker = true
                it.setItem(EquipmentSlot.HEAD, item)
            }
        return Balloon(item, knot, stand)
    }

    private fun above(
        player: Player,
        tick: Int,
    ): Location {
        val at = player.location
        at.pitch = 0f
        val side = at.direction.rotateAroundY(SHOULDER).multiply(ASIDE)
        return at.add(side).add(0.0, HEIGHT + sin(tick / WAVE) * BOB, 0.0)
    }

    private class Balloon(
        val item: ItemStack,
        val knot: Rabbit,
        val stand: ArmorStand,
    ) {
        val parts get() = listOf(knot, stand)
    }

    private companion object {
        const val HEIGHT = 2.6
        const val ASIDE = 0.9
        const val SHOULDER = -2.4
        const val BOB = 0.12
        const val WAVE = 12.0

        /** How far above its feet an armour stand wears its helmet. */
        const val HEAD = 1.4
    }
}
