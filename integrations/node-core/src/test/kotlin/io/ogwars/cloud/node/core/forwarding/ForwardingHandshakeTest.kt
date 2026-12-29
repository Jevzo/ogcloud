package io.ogwars.cloud.node.core.forwarding

import io.ogwars.cloud.node.core.MutableClock
import io.ogwars.cloud.node.core.visibility.HiddenLogin
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class ForwardingHandshakeTest {
    private val player = UUID.fromString("0192d2c1-1a2b-7c3d-8e4f-123456789abc")
    private val skin = """{"name":"textures","value":"abc","signature":"sig"}"""

    private fun handshake(vararg properties: String) =
        listOf("lobby.example", "203.0.113.7", player.toString().replace("-", ""), "[${properties.joinToString(",")}]")
            .joinToString("\u0000")

    private fun token(value: String) = """{"name":"bungeeguard-token","value":"$value"}"""

    @Test
    fun `a login with a known token is taken, without the token in its properties`() {
        val verdict = ForwardingHandshake.verify(handshake(skin, token("new")), setOf("old", "new"))

        val login = verdict.shouldBeInstanceOf<HandshakeVerdict.Accepted>().login
        login.uuid shouldBe player
        login.address shouldBe "203.0.113.7"
        login.propertiesJson shouldBe "[$skin]"
    }

    @Test
    fun `missing, doubled or unknown tokens and broken handshakes are refused`() {
        listOf(
            handshake(skin),
            handshake(token("new"), token("new")),
            handshake(token("stolen")),
            "lobby.example",
            handshake(skin).replace("[", "{"),
        ).forEach { ForwardingHandshake.verify(it, setOf("new")).shouldBeInstanceOf<HandshakeVerdict.Refused>() }
    }

    @Test
    fun `what the proxy says of a hidden moderator is taken out, and counts only with a known token`() {
        val target = UUID.randomUUID()
        val marks =
            HiddenLogin(7, target).toProperties().map { (name, value) ->
                """{"name":"$name","value":"$value"}"""
            }

        val login =
            ForwardingHandshake
                .verify(handshake(skin, *marks.toTypedArray(), token("new")), setOf("new"))
                .shouldBeInstanceOf<HandshakeVerdict.Accepted>()
                .login
        login.hidden shouldBe HiddenLogin(7, target)
        login.propertiesJson shouldBe "[$skin]"

        ForwardingHandshake
            .verify(handshake(*marks.toTypedArray(), token("stolen")), setOf("new"))
            .shouldBeInstanceOf<HandshakeVerdict.Refused>()
    }

    @Test
    fun `tokens are read again once they are older than the cache`() {
        val clock = MutableClock(Instant.parse("2026-11-03T12:00:00Z"))
        var content = "old\n"
        var reads = 0
        val tokens =
            ForwardingTokens(Path.of("tokens"), clock, Duration.ofSeconds(5)) {
                reads++
                content
            }

        tokens.current() shouldBe setOf("old")
        content = "old\nnew\n"
        tokens.current() shouldBe setOf("old")
        clock.advance(Duration.ofSeconds(5))
        tokens.current() shouldBe setOf("old", "new")
        reads shouldBe 2
    }

    @Test
    fun `a token file that cannot be read refuses the login instead of letting it through`() {
        val tokens =
            ForwardingTokens(
                Path.of("tokens"),
                Clock.fixed(Instant.EPOCH, ZoneOffset.UTC),
            ) { throw java.io.IOException("gone") }

        tokens.check(handshake(skin)).shouldBeInstanceOf<HandshakeVerdict.Refused>()
    }
}
