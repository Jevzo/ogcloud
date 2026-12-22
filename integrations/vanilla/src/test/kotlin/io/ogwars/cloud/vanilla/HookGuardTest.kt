package io.ogwars.cloud.vanilla

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class HookGuardTest {
    private val warnings = mutableListOf<String>()
    private val guard = HookGuard { message, error -> warnings += "$message: ${error.message}" }

    @Test
    fun `a failing hook is logged instead of reaching Minecraft's loop`() {
        guard.run("the NPC tracker") { error("boom") }

        warnings shouldContainExactly listOf("OgCloud could not handle the NPC tracker: boom")
    }

    @Test
    fun `a failing question answers its fallback`() {
        guard.ask("a chat line", false) { error("bad rank") } shouldBe false
        guard.ask("a chat line", false) { true } shouldBe true

        warnings shouldContainExactly listOf("OgCloud could not handle a chat line: bad rank")
    }
}
