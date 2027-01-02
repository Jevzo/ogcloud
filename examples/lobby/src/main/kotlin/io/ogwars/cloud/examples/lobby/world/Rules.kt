package io.ogwars.cloud.examples.lobby.world

import org.bukkit.Difficulty
import org.bukkit.GameRule
import org.bukkit.GameRules
import org.bukkit.World

/** What a world may do by itself in a lobby: nothing. It is never saved, since every start brings the template's map. */
internal fun World.standStill(time: Int) {
    OFF.forEach { setGameRule(it, false) }
    ON.forEach { setGameRule(it, true) }
    NONE.forEach { setGameRule(it, 0) }
    difficulty = Difficulty.PEACEFUL
    this.time = time.toLong()
    setStorm(false)
    isThundering = false
    isAutoSave = false
}

private val OFF: List<GameRule<Boolean>> =
    listOf(
        GameRules.ADVANCE_TIME,
        GameRules.ADVANCE_WEATHER,
        GameRules.ALLOW_ENTERING_NETHER_USING_PORTALS,
        GameRules.BLOCK_DROPS,
        GameRules.COMMAND_BLOCKS_WORK,
        GameRules.DROWNING_DAMAGE,
        GameRules.ENTITY_DROPS,
        GameRules.FALL_DAMAGE,
        GameRules.FIRE_DAMAGE,
        GameRules.FREEZE_DAMAGE,
        GameRules.LAVA_SOURCE_CONVERSION,
        GameRules.LOCATOR_BAR,
        GameRules.MOB_DROPS,
        GameRules.MOB_GRIEFING,
        GameRules.PROJECTILES_CAN_BREAK_BLOCKS,
        GameRules.PVP,
        GameRules.RAIDS,
        GameRules.SHOW_ADVANCEMENT_MESSAGES,
        GameRules.SHOW_DEATH_MESSAGES,
        GameRules.SPAWNER_BLOCKS_WORK,
        GameRules.SPAWN_MOBS,
        GameRules.SPAWN_MONSTERS,
        GameRules.SPAWN_PATROLS,
        GameRules.SPAWN_PHANTOMS,
        GameRules.SPAWN_WANDERING_TRADERS,
        GameRules.SPAWN_WARDENS,
        GameRules.SPECTATORS_GENERATE_CHUNKS,
        GameRules.SPREAD_VINES,
        GameRules.TNT_EXPLODES,
        GameRules.WATER_SOURCE_CONVERSION,
    )

private val ON: List<GameRule<Boolean>> = listOf(GameRules.IMMEDIATE_RESPAWN, GameRules.KEEP_INVENTORY)

private val NONE: List<GameRule<Int>> =
    listOf(
        GameRules.FIRE_SPREAD_RADIUS_AROUND_PLAYER,
        GameRules.MAX_SNOW_ACCUMULATION_HEIGHT,
        GameRules.RANDOM_TICK_SPEED,
        GameRules.RESPAWN_RADIUS,
    )
