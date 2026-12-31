package io.ogwars.cloud.messaging

import com.google.protobuf.Message
import com.google.protobuf.Parser
import org.springframework.context.SmartLifecycle
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer
import org.springframework.kafka.listener.MessageListener
import org.springframework.kafka.listener.MessageListenerContainer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/** A service's listener containers, started and stopped with its application context. */
abstract class ListenerContainers : SmartLifecycle {
    protected abstract val containers: List<MessageListenerContainer>

    /** All or none: a container whose start failed counts as running, so only a stopped one can start again. */
    override fun start() =
        try {
            containers.forEach { it.start() }
        } catch (e: Exception) {
            stop()
            throw e
        }

    override fun stop() {
        val ended = CountDownLatch(1)
        stop(ended::countDown)
        ended.await()
    }

    /** All at once, since each first waits for the answer Kafka still owes it ([KafkaComponents.FETCH_WAIT] at most). */
    override fun stop(callback: Runnable) {
        val left = AtomicInteger(containers.size)
        containers.forEach { container ->
            container.stop { if (left.decrementAndGet() == 0) callback.run() }
        }
    }

    override fun isRunning() = containers.any { it.isRunning }
}

/** A container for [topic] that decodes each record with [parser] and hands it to [handle]. */
fun <T : Message> ConcurrentKafkaListenerContainerFactory<String, ByteArray>.protobufContainer(
    topic: String,
    parser: Parser<T>,
    handle: (T) -> Unit,
): ConcurrentMessageListenerContainer<String, ByteArray> =
    createContainer(topic).apply {
        setupMessageListener(MessageListener<String, ByteArray> { handle(it.decode(parser)) })
    }
