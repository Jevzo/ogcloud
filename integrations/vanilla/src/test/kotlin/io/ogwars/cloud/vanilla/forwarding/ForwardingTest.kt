package io.ogwars.cloud.vanilla.forwarding

import io.ogwars.cloud.node.core.forwarding.ForwardedLogin
import io.ogwars.cloud.node.core.forwarding.ForwardingTokens
import io.ogwars.cloud.vanilla.GameProfiles
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import net.minecraft.network.chat.Component
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class ForwardingTest {
    private val uuid = UUID.fromString("0192d2c1-0000-7000-8000-0000000000aa")
    private val skin = """{"name":"textures","value":"abc","signature":"sig"}"""
    private val warnings = mutableListOf<String>()
    private val arriving = mutableListOf<ForwardedLogin>()
    private val refusal = Component.literal("Join through the network's address.")
    private val gate =
        HandshakeGate(
            ForwardingTokens(Path.of("tokens"), Clock.fixed(Instant.EPOCH, ZoneOffset.UTC)) {
                "known\n"
            },
            refusal,
            arriving::add,
            warnings::add,
        )
    private val proxy = InetSocketAddress("10.42.0.7", 41234)

    private fun handshake(token: String) =
        "lobby.local\u0000203.0.113.9\u0000${uuid.toString().replace("-", "")}\u0000" +
            """[$skin,{"name":"bungeeguard-token","value":"$token"}]"""

    @Test
    fun `a forwarded login keeps the player's address and the proxy's port`() {
        val forwarded = gate.check(handshake("known"), proxy).shouldBeInstanceOf<HandshakeOutcome.Forwarded>()

        forwarded.login.uuid shouldBe uuid
        forwarded.address shouldBe InetSocketAddress("203.0.113.9", 41234)
        warnings shouldBe emptyList()
        arriving.map { it.uuid } shouldBe listOf(uuid)
    }

    @Test
    fun `an unknown token is refused with the network's text and logged`() {
        gate.check(handshake("forged"), proxy).shouldBeInstanceOf<HandshakeOutcome.Refused>().reason shouldBe refusal
        warnings.single().startsWith("Refused a handshake from /10.42.0.7:41234") shouldBe true
        arriving shouldBe emptyList()
    }

    @Test
    fun `the forwarded profile carries the proxy's UUID and signed skin under the name the player asked for`() {
        val profile = GameProfiles.forwarded(ForwardedLogin("lobby.local", "203.0.113.9", uuid, "[$skin]"), "Steve")

        profile.id() shouldBe uuid
        profile.name() shouldBe "Steve"
        profile.properties().get("textures").map { listOf(it.value(), it.signature()) } shouldContainExactly
            listOf(listOf("abc", "sig"))
    }
}
