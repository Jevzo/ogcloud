package io.ogwars.cloud.text

import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class GrantedNodesTest {
    @Test
    fun `a rank grants its nodes whatever the capitals`() {
        val rank = GrantedNodes(listOf("essentials.fly", "WorldEdit.Wand"))

        rank.grants("Essentials.Fly") shouldBe true
        rank.grants("worldedit.wand") shouldBe true
        rank.grants("essentials.fly.others") shouldBe false
        rank.grants("essentials") shouldBe false
    }

    @Test
    fun `a wildcard grants what is below it, and a lone one everything`() {
        val rank = GrantedNodes(listOf("Essentials.*", "worldedit.region.*"))

        rank.grants("essentials.fly") shouldBe true
        rank.grants("essentials.fly.others") shouldBe true
        rank.grants("essentials") shouldBe false
        rank.grants("essentialschat.color") shouldBe false
        rank.grants("worldedit.region.set") shouldBe true
        rank.grants("worldedit.wand") shouldBe false
        GrantedNodes(listOf("*")).grants("anything.at.all") shouldBe true
    }

    @Test
    fun `a star that would match nothing is refused`() {
        listOf("*", "essentials.*", "lobby.fly").forEach { shouldNotThrowAny { GrantedNodes.require(it) } }
        listOf("essentials*", "*.fly", "a.*.b", "a.*.*", " ").forEach {
            shouldThrow<IllegalArgumentException> { GrantedNodes.require(it) }
        }
    }
}
