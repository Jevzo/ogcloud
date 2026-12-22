package io.ogwars.cloud.vanilla

import io.kotest.matchers.shouldBe
import net.minecraft.resources.Identifier
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class WorldNamesTest {
    @ParameterizedTest
    @CsvSource(
        "minecraft:overworld, world",
        "minecraft:the_nether, world_nether",
        "minecraft:the_end, world_the_end",
        "mymod:caves, mymod:caves",
    )
    fun `vanilla's dimensions take Paper's names, and others keep their id`(
        dimension: String,
        name: String,
    ) {
        WorldNames.name(Identifier.parse(dimension)) shouldBe name
        WorldNames.dimension(name) shouldBe Identifier.parse(dimension)
    }

    @ParameterizedTest
    @CsvSource("Not A Name", "''")
    fun `a name that is neither Paper's nor an id names no dimension`(name: String) {
        WorldNames.dimension(name) shouldBe null
    }
}
