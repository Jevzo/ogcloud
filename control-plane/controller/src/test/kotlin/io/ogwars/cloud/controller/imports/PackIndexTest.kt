package io.ogwars.cloud.controller.imports

import io.ogwars.cloud.controller.imports.PackFixtures.file
import io.ogwars.cloud.controller.imports.PackFixtures.index
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test

class PackIndexTest {
    @Test
    fun `reads what an import needs`() {
        val pack = PackIndex.parse(index(listOf(file("mods/a.jar", "abc"))))

        pack.name shouldBe "Cobble Pack"
        pack.version shouldBe "1.4.0"
        pack.dependencies shouldBe PackFixtures.FABRIC
        val file = pack.files.single()
        file.path shouldBe "mods/a.jar"
        file.sha512 shouldBe PackFixtures.hash("SHA-512", "abc")
        file.sizeBytes shouldBe 3
        file.onServers shouldBe true
    }

    @Test
    fun `refuses what it does not understand`() {
        refusal("{".toByteArray()) shouldContain "not valid JSON"
        refusal(index(change = mapOf("formatVersion" to 2))) shouldContain "format is 2"
        refusal(index(change = mapOf("game" to "terraria"))) shouldContain "terraria"
        refusal(index(listOf(file("")))) shouldContain "without a path"
        val noSha512 = mapOf("hashes" to mapOf("sha1" to PackFixtures.hash("SHA-1", "x")))
        refusal(index(listOf(file("mods/a.jar", change = noSha512)))) shouldContain "mods/a.jar has no valid sha512"
    }

    @Test
    fun `a pack's own words are cut and lose control characters`() {
        val name = "Evil\u001b[31m\n" + "x".repeat(500)

        val printed = PackIndex.parse(index(change = mapOf("name" to name))).name

        printed.length shouldBe 100
        printed.any(Char::isISOControl) shouldBe false
    }

    private fun refusal(json: ByteArray) = shouldThrow<PackRefusedException> { PackIndex.parse(json) }.message.orEmpty()
}
