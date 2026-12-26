package io.ogwars.cloud.vanilla

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.time.InstantSource

class HookGuardTest {
    private val warnings = mutableListOf<String>()
    private var now = Instant.parse("2026-12-26T12:00:00Z")
    private val guard = HookGuard(InstantSource { now }) { message, error -> warnings += "$message: ${error.message}" }

    @Test
    fun `a failing hook is logged instead of reaching Minecraft's loop`() {
        guard.run("the NPC tracker") { error("boom") }

        warnings shouldContainExactly listOf("OgCloud could not handle the NPC tracker: boom")
    }

    @Test
    fun `an error is caught too, and a hook that keeps failing is logged once a minute`() {
        guard.run("the NPC tracker") { throw NoSuchMethodError("moved") }
        guard.run("the NPC tracker") { error("again") }
        guard.run("a join") { error("other") }
        now += Duration.ofMinutes(1)
        guard.run("the NPC tracker") { error("later") }

        warnings shouldContainExactly
            listOf(
                "OgCloud could not handle the NPC tracker: moved",
                "OgCloud could not handle a join: other",
                "OgCloud could not handle the NPC tracker: later",
            )
    }

    @Test
    fun `a failing question answers its fallback`() {
        guard.ask("a chat line", false) { error("bad rank") } shouldBe false
        guard.ask("a chat line", false) { true } shouldBe true

        warnings shouldContainExactly listOf("OgCloud could not handle a chat line: bad rank")
    }
}
