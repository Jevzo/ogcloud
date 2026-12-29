package io.ogwars.cloud.vanilla.forwarding

import io.ogwars.cloud.node.core.forwarding.ForwardedLogin
import io.ogwars.cloud.node.core.forwarding.ForwardingTokens
import io.ogwars.cloud.node.core.forwarding.HandshakeVerdict
import net.minecraft.network.chat.Component
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketAddress

/** What a login's handshake comes to: forwarded by one of OgCloud's proxies, or refused. */
sealed interface HandshakeOutcome {
    /** The player's real [address], with the port the proxy connected from. */
    data class Forwarded(
        val login: ForwardedLogin,
        val address: InetSocketAddress,
    ) : HandshakeOutcome

    data class Refused(
        val reason: Component,
    ) : HandshakeOutcome
}

/**
 * Checks every login's handshake against the mounted BungeeGuard tokens (D-0065, D-0261), the same check Paper and
 * PandaSpigot run; the handshake mixin asks it before the login starts.
 */
class HandshakeGate(
    private val tokens: ForwardingTokens,
    private val refusal: Component,
    private val arriving: (ForwardedLogin) -> Unit,
    private val warn: (String) -> Unit,
) {
    fun check(
        host: String,
        remote: SocketAddress,
    ): HandshakeOutcome =
        when (val verdict = tokens.check(host)) {
            is HandshakeVerdict.Accepted -> {
                arriving(verdict.login)
                val port = (remote as? InetSocketAddress)?.port ?: 0
                // A literal, so a forwarded address never causes a DNS lookup.
                HandshakeOutcome.Forwarded(
                    verdict.login,
                    InetSocketAddress(InetAddress.ofLiteral(verdict.login.address), port),
                )
            }

            is HandshakeVerdict.Refused -> {
                warn("Refused a handshake from $remote: ${verdict.reason}")
                HandshakeOutcome.Refused(refusal)
            }
        }
}
