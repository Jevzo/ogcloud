package io.ogwars.cloud.images

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.time.Duration
import java.util.UUID

/** How a server answered a login's first packets. */
internal sealed interface LoginAnswer {
    /** The login goes on: the server switched compression on or named the player. */
    data object Taken : LoginAnswer

    data class Refused(
        val reason: String,
    ) : LoginAnswer
}

/** A login as Velocity forwards it in BungeeGuard mode (D-0065), with [token] among the player's properties. */
internal class ForwardedLogin(
    private val token: String,
    private val player: UUID = UUID.randomUUID(),
) {
    fun answer(
        host: String,
        port: Int,
        protocol: Int,
    ): LoginAnswer =
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), TIMEOUT)
            socket.soTimeout = TIMEOUT
            socket.getOutputStream().write(handshake(port, protocol) + start(protocol))
            val answer = DataInputStream(socket.getInputStream())
            answer.readVarInt()
            if (answer.readVarInt() == DISCONNECT) {
                LoginAnswer.Refused(String(answer.readNBytes(answer.readVarInt())))
            } else {
                LoginAnswer.Taken
            }
        }

    private fun handshake(
        port: Int,
        protocol: Int,
    ) = packet {
        val properties = """[{"name":"bungeeguard-token","value":"$token"}]"""
        writeVarInt(protocol)
        writeText(
            listOf("smoke.test", "203.0.113.7", player.toString().replace("-", ""), properties).joinToString("\u0000"),
        )
        writeShort(port)
        writeVarInt(LOGIN)
    }

    private fun start(protocol: Int) =
        packet {
            writeText("Smoke")
            if (protocol >= NAMES_CARRY_IDS) {
                writeLong(player.mostSignificantBits)
                writeLong(player.leastSignificantBits)
            }
        }

    /** Both packets of a client's login have the id 0. */
    private fun packet(body: DataOutputStream.() -> Unit): ByteArray {
        val content = ByteArrayOutputStream()
        DataOutputStream(content).run {
            writeVarInt(0)
            body()
        }
        val framed = ByteArrayOutputStream()
        DataOutputStream(framed).run {
            writeVarInt(content.size())
            write(content.toByteArray())
        }
        return framed.toByteArray()
    }

    private companion object {
        const val DISCONNECT = 0
        const val LOGIN = 2

        /** Since 1.20.2 a login's name always comes with the player's id. */
        const val NAMES_CARRY_IDS = 764
        const val VAR_INT_BITS = 7
        const val VAR_INT_MORE = 0x80
        val TIMEOUT = Duration.ofSeconds(30).toMillis().toInt()

        fun DataOutputStream.writeText(text: String) {
            val bytes = text.toByteArray()
            writeVarInt(bytes.size)
            write(bytes)
        }

        fun DataOutputStream.writeVarInt(value: Int) {
            var rest = value
            while (rest >= VAR_INT_MORE) {
                writeByte(rest % VAR_INT_MORE or VAR_INT_MORE)
                rest = rest ushr VAR_INT_BITS
            }
            writeByte(rest)
        }

        fun DataInputStream.readVarInt(): Int {
            var value = 0
            var shift = 0
            do {
                val byte = readUnsignedByte()
                value = value or (byte % VAR_INT_MORE shl shift)
                shift += VAR_INT_BITS
            } while (byte >= VAR_INT_MORE)
            return value
        }
    }
}
