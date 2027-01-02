package io.ogwars.cloud.examples.core

import io.ogwars.cloud.sdk.LiveChannels
import io.ogwars.cloud.sdk.LiveMessage
import io.ogwars.cloud.sdk.Subscription
import java.util.function.Consumer

/** Live channels that deliver at once to everybody who holds them, as OgCloud does a moment later. */
class FakeChannels : LiveChannels {
    /** Loses every message, as live channels may. */
    var silent = false
    private val listeners = mutableListOf<Pair<String, Consumer<LiveMessage>>>()

    override fun publish(
        channel: String,
        typeId: String,
        payload: ByteArray,
    ) {
        if (silent) return
        val message =
            object : LiveMessage {
                override val channel = channel
                override val senderServerId = "sender"
                override val typeId = typeId

                override fun payload() = payload.copyOf()
            }
        listeners.filter { it.first == channel }.forEach { it.second.accept(message) }
    }

    override fun subscribe(
        channel: String,
        listener: Consumer<LiveMessage>,
    ): Subscription {
        val entry = channel to listener
        listeners += entry
        return Subscription { listeners -= entry }
    }
}
