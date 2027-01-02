package io.ogwars.cloud.examples.lobby.cosmetic

import org.bukkit.Color
import org.bukkit.FireworkEffect
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.entity.Firework
import org.bukkit.entity.Player
import org.bukkit.entity.Snowball
import java.util.random.RandomGenerator

/** What gadgets do. None of it touches a block or hurts anybody. */
internal class Gadgets(
    private val companions: Companions,
    private val random: RandomGenerator,
) {
    fun use(
        player: Player,
        trick: Trick,
    ) = when (trick) {
        Trick.SNOWBALL -> snowball(player)
        Trick.FIREWORK -> firework(player)
        Trick.CONFETTI -> confetti(player)
    }

    private fun snowball(player: Player) {
        companions.add(player, player.eyeLocation, Snowball::class.java) {
            it.shooter = player
            it.velocity = player.location.direction.multiply(THROW)
        }
        sound(player, Sound.ENTITY_SNOWBALL_THROW)
    }

    private fun firework(player: Player) {
        companions.add(player, player.location, Firework::class.java) { rocket ->
            rocket.fireworkMeta =
                rocket.fireworkMeta.apply {
                    power = 1
                    addEffect(
                        FireworkEffect
                            .builder()
                            .with(SHAPES.any())
                            .withColor(COLOURS.any(), COLOURS.any())
                            .withFade(Color.WHITE)
                            .withTrail()
                            .build(),
                    )
                }
        }
        sound(player, Sound.ENTITY_FIREWORK_ROCKET_LAUNCH)
    }

    private fun confetti(player: Player) {
        COLOURS.forEach {
            Particle.DUST
                .builder()
                .location(player.eyeLocation.add(0.0, ABOVE, 0.0))
                .color(it)
                .count(PIECES)
                .offset(WIDE, WIDE, WIDE)
                .receivers(player.witnesses())
                .spawn()
        }
        sound(player, Sound.ENTITY_FIREWORK_ROCKET_TWINKLE)
    }

    private fun sound(
        player: Player,
        sound: Sound,
    ) = player.witnesses().forEach { it.playSound(player.location, sound, QUIET, 1f) }

    private fun <T> List<T>.any(): T = this[random.nextInt(size)]

    private companion object {
        const val THROW = 1.5
        const val ABOVE = 0.8
        const val WIDE = 0.7
        const val PIECES = 15
        const val QUIET = 0.5f
        val SHAPES = listOf(FireworkEffect.Type.BALL_LARGE, FireworkEffect.Type.BURST, FireworkEffect.Type.STAR)
        val COLOURS = listOf(Color.RED, Color.LIME, Color.AQUA, Color.YELLOW, Color.FUCHSIA)
    }
}
