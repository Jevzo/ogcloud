package io.ogwars.cloud.domain.common

/** Far more than any server calls a world, and as much as its folder may be called. */
private const val MAX_WORLD_NAME = 255

/** Refuses what cannot be the name of a world, before something in it is saved. */
internal fun requireWorldName(world: String) =
    require(world.isNotBlank() && world.length <= MAX_WORLD_NAME && world.none(Char::isISOControl)) {
        "A world's name has 1 to $MAX_WORLD_NAME characters"
    }
