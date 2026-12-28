package io.ogwars.cloud.text

import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test

class PortalShapeTest {
    @Test
    fun `a round portal and one as large as it gets are shapes`() {
        shouldNotThrowAny {
            PortalShape(listOf(".##.", "####", ".##.")).requireValid()
            PortalShape(List(PortalShape.MAX_SIDE) { "#".repeat(PortalShape.MAX_SIDE) }).requireValid()
        }
    }

    @Test
    fun `what is no shape is refused with its reason`() {
        mapOf(
            emptyList<String>() to "1 to 64 rows",
            List(65) { "#" } to "not 65",
            listOf("") to "blocks wide",
            listOf("#".repeat(65)) to "blocks wide",
            listOf("##", "#") to "same length",
            listOf("#x") to "only '#' and '.'",
            listOf("..", "..") to "at least one block",
        ).forEach { (rows, reason) ->
            shouldThrow<IllegalArgumentException> { PortalShape(rows).requireValid() }.message shouldContain reason
        }
    }
}
