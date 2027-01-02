package io.ogwars.cloud.examples.core

import io.ogwars.cloud.sdk.LiveChannels
import io.ogwars.cloud.sdk.Subscription
import com.google.gson.Gson
import com.google.gson.JsonParseException
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer
import java.util.UUID

/** Words for [players], and for everybody on the server [server], whichever proxy they are on. */
class Tell(
    val players: Collection<UUID>,
    val server: String?,
    val text: Component,
    /** Whoever `/r` answers from now on, if this is a private message. */
    val from: UUID?,
)

/** Hears what the plugins of other servers and proxies have to say. */
interface SignalListener {
    fun told(tell: Tell)

    /** Parties of [players] are not what they were. */
    fun partyChanged(players: Collection<UUID>)

    /** A menu on a game server asks for a command of a player. */
    fun asked(
        player: UUID,
        command: String,
    )
}

/**
 * What the network's servers and proxies tell each other over OgCloud's live channels. A message may get lost, so nothing
 * depends on one: the truth is in the database.
 */
class Signals(
    private val channels: LiveChannels,
) {
    private val gson = Gson()
    private val texts = GsonComponentSerializer.gson()

    fun tell(tell: Tell) {
        if (tell.players.isEmpty() && tell.server == null) return
        send(TELL, TellMessage(tell.players.toList(), tell.server, texts.serialize(tell.text), tell.from))
    }

    fun partyChanged(players: Collection<UUID>) = send(PARTY, PartyMessage(players.toList()))

    fun ask(
        player: UUID,
        command: String,
    ) = send(RUN, RunMessage(player, command))

    fun listen(listener: SignalListener): Subscription =
        channels.subscribe(CHANNEL) { message ->
            val json = message.payload().decodeToString()
            try {
                when (message.typeId) {
                    TELL -> listener.told(gson.fromJson(json, TellMessage::class.java).read())
                    PARTY -> listener.partyChanged(gson.fromJson(json, PartyMessage::class.java).players)
                    RUN -> gson.fromJson(json, RunMessage::class.java).let { listener.asked(it.player, it.command) }
                }
            } catch (e: JsonParseException) {
                log.log(System.Logger.Level.WARNING, "Could not read a message from ${message.senderServerId}", e)
            }
        }

    private fun send(
        type: String,
        message: Any,
    ) = channels.publish(CHANNEL, type, gson.toJson(message).encodeToByteArray())

    private fun TellMessage.read() = Tell(players, server, texts.deserialize(text), from)

    private class TellMessage(
        val players: List<UUID>,
        val server: String?,
        val text: String,
        val from: UUID?,
    )

    private class PartyMessage(
        val players: List<UUID>,
    )

    private class RunMessage(
        val player: UUID,
        val command: String,
    )

    private companion object {
        const val CHANNEL = "examples.network"
        const val TELL = "tell"
        const val PARTY = "party"
        const val RUN = "run"
        private val log = System.getLogger(Signals::class.java.name)
    }
}
