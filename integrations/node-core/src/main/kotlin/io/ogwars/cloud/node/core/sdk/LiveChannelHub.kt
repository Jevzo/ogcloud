package io.ogwars.cloud.node.core.sdk

import io.ogwars.cloud.contracts.LiveChannelLimits
import io.ogwars.cloud.contracts.node.v1.LiveChannelDelivery
import io.ogwars.cloud.contracts.node.v1.LiveChannelPublish
import io.ogwars.cloud.contracts.node.v1.SessionRequest
import io.ogwars.cloud.node.client.NodeSession
import io.ogwars.cloud.sdk.LiveChannels
import io.ogwars.cloud.sdk.LiveMessage
import io.ogwars.cloud.sdk.Subscription
import com.google.protobuf.ByteString
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.function.Consumer

/**
 * Live channels over the gateway session (D-0116): at most once, so a publish while reconnecting is dropped. The
 * gateway's limits are checked here first, so plugin authors see a mistake at once. Each listener gets its messages in
 * order on [callbacks], so one that blocks holds up nobody else's.
 */
internal class LiveChannelHub(
    private val session: NodeSession,
    private val callbacks: Executor,
    nanoTime: () -> Long = System::nanoTime,
) : LiveChannels {
    private val log = System.getLogger(LiveChannelHub::class.java.name)
    private val subscribers = ConcurrentHashMap<String, CopyOnWriteArrayList<Subscriber>>()
    private val budget = PublishBudget(nanoTime)

    private inner class Subscriber(
        private val channel: String,
        private val listener: Consumer<LiveMessage>,
    ) : Subscription {
        private val deliveries = SerialExecutor(callbacks)

        fun deliver(message: LiveMessage) =
            deliveries.execute {
                runCatching { listener.accept(message) }.onFailure {
                    log.log(System.Logger.Level.WARNING, "A live-channel listener on $channel failed", it)
                }
            }

        override fun close() = unsubscribe(channel, this)
    }

    override fun publish(
        channel: String,
        typeId: String,
        payload: ByteArray,
    ) {
        checkChannel(channel)
        require(typeId.length in 1..LiveChannelLimits.MAX_TYPE_ID_LENGTH) {
            "typeId must be 1 to ${LiveChannelLimits.MAX_TYPE_ID_LENGTH} characters"
        }
        require(payload.size <= LiveChannelLimits.MAX_PAYLOAD_BYTES) {
            "payload is larger than ${LiveChannelLimits.MAX_PAYLOAD_BYTES} bytes"
        }
        if (!budget.take()) {
            budget.report()?.let { dropped ->
                log.log(
                    System.Logger.Level.WARNING,
                    "Dropped $dropped live-channel messages, the last one to $channel: a server publishes at most " +
                        "${LiveChannelLimits.PUBLISHES_PER_SECOND} a second",
                )
            }
            return
        }
        val publish =
            LiveChannelPublish
                .newBuilder()
                .setChannel(channel)
                .setTypeId(typeId)
                .setPayload(ByteString.copyFrom(payload))
        if (!session.send(SessionRequest.newBuilder().setLivePublish(publish).build())) {
            log.log(System.Logger.Level.DEBUG, "Dropped a publish to {0}: not connected", channel)
        }
    }

    override fun subscribe(
        channel: String,
        listener: Consumer<LiveMessage>,
    ): Subscription {
        checkChannel(channel)
        val subscriber = Subscriber(channel, listener)
        // The session is told inside compute, so a racing last unsubscribe cannot undo this subscribe.
        subscribers.compute(channel) { _, held ->
            check(held != null || subscribers.size < LiveChannelLimits.MAX_SUBSCRIPTIONS) {
                "A server subscribes to at most ${LiveChannelLimits.MAX_SUBSCRIPTIONS} channels"
            }
            if (held == null) session.subscribe(channel)
            (held ?: CopyOnWriteArrayList()).apply { add(subscriber) }
        }
        return subscriber
    }

    /** Hands a message to the channel's listeners; one listener's failure does not stop the others. */
    fun deliver(message: LiveChannelDelivery) {
        val held = subscribers[message.channel] ?: return
        val view = MessageView(message.channel, message.senderServerId, message.typeId, message.payload)
        held.forEach { it.deliver(view) }
    }

    private fun unsubscribe(
        channel: String,
        subscriber: Subscriber,
    ) {
        subscribers.computeIfPresent(channel) { _, held ->
            held.remove(subscriber)
            if (held.isEmpty()) {
                session.unsubscribe(channel)
                null
            } else {
                held
            }
        }
    }

    private fun checkChannel(channel: String) =
        require(CHANNEL.matches(channel)) { "Channel '$channel' must be 1 to 64 of a-z 0-9 . _ : -" }

    private class MessageView(
        override val channel: String,
        override val senderServerId: String,
        override val typeId: String,
        private val bytes: ByteString,
    ) : LiveMessage {
        override fun payload(): ByteArray = bytes.toByteArray()
    }

    private companion object {
        val CHANNEL = Regex(LiveChannelLimits.CHANNEL_PATTERN)
    }
}
