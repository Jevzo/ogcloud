package io.ogwars.cloud.examples.lobby.look

import io.ogwars.cloud.examples.lobby.Config
import org.bukkit.Particle
import org.bukkit.WeatherType
import org.bukkit.entity.Player

/** Snow for those who like it. It falls on their screen alone, so none of it stays. */
internal class Snow(
    config: Config,
) {
    /** Minecraft's own snowfall, which is rain where the map's biome is warm. */
    private val weather = config.switch("weather", true)
    private val flakes = config.number("flakes", 0..MOST, FLAKES)

    fun set(
        player: Player,
        on: Boolean,
    ) {
        if (!weather) return
        if (on) player.setPlayerWeather(WeatherType.DOWNFALL) else player.resetPlayerWeather()
    }

    /** A few times a second, for everybody who has it on. */
    fun fall(players: Collection<Player>) {
        if (flakes == 0) return
        players.forEach {
            it.spawnParticle(
                Particle.SNOWFLAKE,
                it.eyeLocation.add(0.0, ABOVE, 0.0),
                flakes,
                AROUND,
                ABOVE,
                AROUND,
                0.0,
            )
        }
    }

    private companion object {
        const val MOST = 200
        const val FLAKES = 12
        const val ABOVE = 2.0
        const val AROUND = 7.0
    }
}
