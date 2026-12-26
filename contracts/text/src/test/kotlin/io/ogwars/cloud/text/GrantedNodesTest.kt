package io.ogwars.cloud.text

import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvFileSource

class GrantedNodesTest {
    @ParameterizedTest
    @CsvFileSource(resources = ["/granted-nodes.csv"], numLinesToSkip = 1)
    fun `a rank grants its nodes, what is below its wildcards, and with a lone one everything`(
        held: String,
        asked: String,
        granted: Boolean,
    ) {
        GrantedNodes(listOf("lobby.fly", held)).grants(asked) shouldBe granted
    }

    @Test
    fun `a star that would match nothing is refused`() {
        listOf("*", "essentials.*", "lobby.fly").forEach { shouldNotThrowAny { GrantedNodes.require(it) } }
        listOf("essentials*", "*.fly", "a.*.b", "a.*.*", " ").forEach {
            shouldThrow<IllegalArgumentException> { GrantedNodes.require(it) }
        }
    }
}
