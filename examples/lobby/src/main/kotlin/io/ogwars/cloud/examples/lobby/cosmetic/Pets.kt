package io.ogwars.cloud.examples.lobby.cosmetic

import org.bukkit.Location
import org.bukkit.Server
import org.bukkit.entity.Ageable
import org.bukkit.entity.Mob
import org.bukkit.entity.Player
import java.util.UUID

/** Creatures that walk along with their owner and do nothing else. */
internal class Pets(
    private val server: Server,
    private val companions: Companions,
) {
    private val walking = mutableMapOf<UUID, Pet>()

    fun give(
        player: Player,
        pet: Effect.Pet,
    ) {
        take(player.uniqueId)
        val mob =
            companions.add(player, beside(player), pet.type) {
                (it as? Ageable)?.run { if (pet.baby) setBaby() else setAdult() }
                it.canPickupItems = false
                it.isCollidable = false
                it.equipment.clear()
            }
        server.mobGoals.removeAllGoals(mob)
        walking[player.uniqueId] = Pet(pet, mob)
    }

    fun take(player: UUID) {
        walking.remove(player)?.let { companions.remove(player, it.mob) }
    }

    /** A few times a second. */
    fun follow(players: Collection<Player>) =
        players.forEach { player ->
            val pet = walking[player.uniqueId] ?: return@forEach
            when {
                !pet.mob.isValid -> {
                    give(player, pet.effect)
                }

                pet.mob.world != player.world || far(pet.mob, player, LOST) -> {
                    pet.mob.teleport(beside(player))
                }

                far(pet.mob, player, NEAR) -> {
                    pet.mob.pathfinder.moveTo(player, HURRY)
                }

                else -> {
                    pet.mob.pathfinder.stopPathfinding()
                    pet.mob.lookAt(player)
                }
            }
        }

    private fun far(
        mob: Mob,
        player: Player,
        distance: Double,
    ) = mob.location.distanceSquared(player.location) > distance * distance

    private fun beside(player: Player): Location = player.location.apply { pitch = 0f }

    private class Pet(
        val effect: Effect.Pet,
        val mob: Mob,
    )

    private companion object {
        const val NEAR = 3.0
        const val LOST = 14.0
        const val HURRY = 1.3
    }
}
