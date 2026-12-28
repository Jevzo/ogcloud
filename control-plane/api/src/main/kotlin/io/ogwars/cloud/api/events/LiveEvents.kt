package io.ogwars.cloud.api.events

import io.ogwars.cloud.api.web.ApiException
import io.ogwars.cloud.api.web.Ticket
import io.ogwars.cloud.api.web.Tickets
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.store.OneTimeKind
import org.slf4j.LoggerFactory
import org.springframework.context.event.ContextClosedEvent
import org.springframework.context.event.EventListener
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import java.io.IOException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Who opens a stream, what they may see and how long it lasts: as long as the access token it was opened with (D-0330). */
data class StreamGrant(
    val caller: Actor,
    val permissions: Set<String>,
    val lifetime: Duration,
)

/** Single-use tickets that let an EventSource, which sends no headers, open the stream (D-0105). */
@Component
class EventTickets(
    private val tickets: Tickets,
    private val clock: Clock,
) {
    fun issue(
        caller: Actor,
        permissions: Set<String>,
        tokenExpiresAt: Instant,
    ): Ticket =
        tickets.issue(
            OneTimeKind.SSE_TICKET,
            (listOf(tokenExpiresAt.toString(), caller.toString()) + permissions).joinToString(SEPARATOR),
        )

    /** Null once the ticket is used or expired, or its access token has ended. */
    fun redeem(ticket: String): StreamGrant? {
        val (expiresAt, caller, permissions) = parse(tickets.redeem(OneTimeKind.SSE_TICKET, ticket) ?: return null)
        val left = Duration.between(clock.instant(), expiresAt)
        return if (left.isPositive) StreamGrant(caller, permissions, minOf(left, LONGEST_STREAM)) else null
    }

    private fun parse(value: String): Triple<Instant, Actor, Set<String>> {
        val parts = value.split(SEPARATOR)
        return Triple(Instant.parse(parts[0]), Actor.parse(parts[1]), parts.drop(2).toSet())
    }

    private companion object {
        /** In no id and no permission. */
        const val SEPARATOR = "\n"
        val LONGEST_STREAM: Duration = Duration.ofMinutes(5)
    }
}

/** A caller has as many streams open on this replica as one may have. */
class TooManyStreamsException :
    ApiException(HttpStatus.TOO_MANY_REQUESTS, "You have too many live-update streams open; close some first")

/** This replica is ending its streams to shut down; the client opens its stream again, on another replica. */
class ShuttingDownException :
    ApiException(HttpStatus.SERVICE_UNAVAILABLE, "This API replica is shutting down; open the stream again")

/**
 * The open live-update streams of this replica; each event reaches only callers holding its permission. Every
 * stream has its own queue drained on a virtual thread, so a slow or vanished client never holds up the Kafka
 * consumers or the other streams (D-0105).
 */
@Component
class LiveEvents {
    private val log = LoggerFactory.getLogger(javaClass)
    private val subscribers = CopyOnWriteArraySet<Subscriber>()
    private var shuttingDown = false

    private class Outgoing(
        val name: String,
        val event: SseEmitter.SseEventBuilder,
    )

    private inner class Subscriber(
        val grant: StreamGrant,
        val emitter: SseEmitter,
    ) {
        private val queue = LinkedBlockingQueue<Outgoing>(QUEUE_CAPACITY)
        private val sender = Thread.ofVirtual().name("live-events").unstarted(::drain)

        fun start() = sender.start()

        /** False when the client falls too far behind. */
        fun offer(outgoing: Outgoing): Boolean = queue.offer(outgoing)

        fun stop() {
            subscribers.remove(this)
            sender.interrupt()
        }

        private fun drain() {
            try {
                while (true) send(queue.take())
            } catch (_: InterruptedException) {
                // The stream ended.
            }
        }

        private fun send(outgoing: Outgoing) {
            try {
                emitter.send(outgoing.event)
            } catch (e: IOException) {
                // The container fails the request itself after a failed write; completing it again would throw.
                log.debug("A live-update client went away", e)
                stop()
            } catch (e: IllegalStateException) {
                // Without a cause the emitter had completed; with one, the event could not be written.
                if (e.cause == null) {
                    stop()
                } else {
                    log.error("Could not send the live-update event {}", outgoing.name, e)
                    end(e)
                }
            }
        }

        /** Ends the stream with an error, so the client reconnects and refetches. */
        fun end(error: Exception) = finish { completeWithError(error) }

        /** Ends the stream as finished; the client reconnects, to another replica when this one shuts down. */
        fun close() = finish(SseEmitter::complete)

        private fun finish(completion: SseEmitter.() -> Unit) {
            stop()
            // A write still in progress holds the emitter until the client takes it, so the caller never waits for it.
            Thread.ofVirtual().name("live-events-end").start {
                try {
                    emitter.completion()
                } catch (e: IllegalStateException) {
                    log.debug("A live-update client went away before its stream was ended", e)
                }
            }
        }
    }

    /** The stream ends with its grant; the client reconnects with a new ticket. */
    @Synchronized
    fun subscribe(
        grant: StreamGrant,
        emitter: SseEmitter = SseEmitter(grant.lifetime.toMillis().coerceAtLeast(1)),
    ): SseEmitter {
        if (shuttingDown) throw ShuttingDownException()
        if (subscribers.count { it.grant.caller == grant.caller } >= MAX_PER_CALLER) throw TooManyStreamsException()
        val subscriber = Subscriber(grant, emitter)
        emitter.onCompletion(subscriber::stop)
        // Completing at the timeout ends the stream cleanly; left open, Spring fails the committed response.
        emitter.onTimeout {
            subscriber.stop()
            emitter.complete()
        }
        emitter.onError { subscriber.stop() }
        // Commits the response at once, so the client knows the stream is open before the first event.
        subscriber.offer(Outgoing(OPENED, SseEmitter.event().comment(OPENED)))
        subscribers += subscriber
        subscriber.start()
        return emitter
    }

    fun publish(
        name: String,
        data: Any,
        permission: String,
        except: Actor? = null,
    ) = subscribers
        .filter { permission in it.grant.permissions && it.grant.caller != except }
        .forEach { enqueue(it, Outgoing(name, SseEmitter.event().name(name).data(data, MediaType.APPLICATION_JSON))) }

    // Open streams would hold the graceful shutdown until the pod is killed, its database connections still open;
    // a client reconnecting at once would land here again, so no new stream opens after this.
    @EventListener(ContextClosedEvent::class)
    @Synchronized
    fun endStreams() {
        shuttingDown = true
        subscribers.forEach { it.close() }
    }

    // Proxies close idle connections; a comment line keeps the stream open without waking the client.
    @Scheduled(fixedDelay = KEEP_ALIVE_SECONDS, timeUnit = TimeUnit.SECONDS)
    fun keepAlive() = subscribers.forEach { enqueue(it, Outgoing(KEEP_ALIVE, SseEmitter.event().comment(KEEP_ALIVE))) }

    private fun enqueue(
        subscriber: Subscriber,
        outgoing: Outgoing,
    ) {
        if (!subscriber.offer(outgoing)) {
            log.warn("Ending a live-update stream that fell {} events behind", QUEUE_CAPACITY)
            subscriber.end(IllegalStateException("The client fell too far behind"))
        }
    }

    companion object {
        private const val OPENED = "opened"
        private const val KEEP_ALIVE = "keep-alive"
        private const val KEEP_ALIVE_SECONDS = 25L
        internal const val QUEUE_CAPACITY = 1_000

        /** Each holds a connection and a queue; somebody with a tab per screen stays far below. */
        internal const val MAX_PER_CALLER = 32
    }
}
