package io.ogwars.cloud.vanilla

import net.minecraft.resources.Identifier
import net.minecraft.world.level.Level

/**
 * The world names OgCloud uses on Fabric and NeoForge (D-0270): vanilla's three dimensions under Paper's names, so
 * NPCs read the same on every platform; any other dimension keeps its id.
 */
object WorldNames {
    private val paperNames =
        mapOf(
            Identifier.withDefaultNamespace("overworld") to "world",
            Identifier.withDefaultNamespace("the_nether") to "world_nether",
            Identifier.withDefaultNamespace("the_end") to "world_the_end",
        )
    private val dimensions = paperNames.entries.associate { (dimension, name) -> name to dimension }

    fun of(level: Level): String = name(level.dimension().identifier())

    fun name(dimension: Identifier): String = paperNames[dimension] ?: dimension.toString()

    /** Null for a name that is neither Paper's nor a dimension id. */
    fun dimension(name: String): Identifier? =
        dimensions[name] ?: name.takeIf { it.contains(':') }?.let(Identifier::tryParse)
}
