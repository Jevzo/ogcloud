package io.ogwars.cloud.contracts

private val PLAYER_NAME = Regex(PlayerNames.PATTERN)

fun isPlayerName(name: String): Boolean = PLAYER_NAME.matches(name)
