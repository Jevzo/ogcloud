package io.ogwars.cloud.messaging

import com.google.protobuf.Message
import com.google.protobuf.Parser
import org.slf4j.LoggerFactory
import org.springframework.context.SmartLifecycle
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer
import org.springframework.kafka.listener.MessageListener
import org.springframework.kafka.listener.MessageListenerContainer
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** A service's listener containers, started and stopped with its application context. */
abstract class ListenerContainers : SmartLifecycle {
    protected abstract val containers: List<MessageListenerContainer>

    private val log = LoggerFactory.getLogger(javaClass)

    /** All or none: a container whose start failed counts as running, so only a stopped one can start again. */
    override fun start() =
        try {
            containers.forEach { it.start() }
        } catch (e: Exception) {
            // Not by stop(): to a subclass that means the service ends, and it would not try again.
            await(::stopAll)
            throw e
        }

    override fun stop() = await(::stop)

    override fun stop(callback: Runnable) = stopAll(callback)

    override fun isRunning() = containers.any { it.isRunning }

    /** All at once, since each first waits for the answer Kafka still owes it ([KafkaComponents.FETCH_WAIT] at most). */
    private fun stopAll(callback: Runnable) {
        // One more than there are, so that it ends only here or later, also without any container.
        val left = AtomicInteger(containers.size + 1)
        val ended = Runnable { if (left.decrementAndGet() == 0) callback.run() }
        containers.forEach { container ->
            try {
                container.stop(ended)
            } catch (e: RuntimeException) {
                log.error("A Kafka consumer did not stop", e)
                ended.run()
            }
        }
        ended.run()
    }

    private fun await(stop: (Runnable) -> Unit) {
        val ended = CountDownLatch(1)
        stop(ended::countDown)
        if (!ended.await(STOP_PATIENCE.toSeconds(), TimeUnit.SECONDS)) {
            log.warn("Kafka consumers still run {} after they were told to stop", STOP_PATIENCE)
        }
    }

    private companion object {
        /** Several times what a consumer needs, whose record is done and whose question to Kafka has ended. */
        val STOP_PATIENCE: Duration = Duration.ofSeconds(10)
    }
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
