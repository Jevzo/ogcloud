package io.ogwars.cloud.controller.consume

import io.ogwars.cloud.contracts.events.v1.ChatSaid
import io.ogwars.cloud.contracts.events.v1.SaidLine
import io.ogwars.cloud.contracts.toInstant
import io.ogwars.cloud.domain.common.compactHex
import io.ogwars.cloud.domain.moderation.ChatLine
import io.ogwars.cloud.domain.store.ChatMemory
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.ServerStateStore
import io.ogwars.cloud.messaging.toUuid
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** `ogcloud.chat.said`: remembered for the reports of the next 15 minutes, then forgotten (D-0365). */
@Component
class ChatSaidHandler(
    private val servers: ServerStateStore,
    private val players: PlayerStore,
    private val memory: ChatMemory,
    private val clock: Clock,
) {
    fun handle(said: ChatSaid) {
        val server = said.serverId.toUuid("server_id")
        val name = servers.get(server)?.value?.displayName ?: server.compactHex()
        val passedOn = said.metadata.occurredAt.toInstant()
        val now = clock.instant()
        val (answers, others) =
            said.linesList
                .mapIndexedNotNull { index, line ->
                    // Nobody has read what went to an id that is no player's.
                    val recipient = recipientOf(line) ?: return@mapIndexedNotNull null
                    line to line(line, recipient, "${said.metadata.eventId}/$index", name, passedOn)
                }.partition { (line, _) -> line.reply }
        memory.remember(server, others.map { it.second }, now)
        memory.remember(server, answers.mapNotNull { addressed(it.second, now) }, now)
    }

    /**
     * An answer goes to whoever its writer wrote with last. With several of them that is a guess, and a private message
     * must never show up between two others, so it is left out (D-0367).
     */
    private fun addressed(
        answer: ChatLine,
        now: Instant,
    ): ChatLine? =
        memory.partners(answer.playerName, now).singleOrNull()?.let {
            answer.copy(recipientName = it)
        }

    /** Empty for what names nobody. */
    private fun recipientOf(line: SaidLine): String? =
        if (line.recipientUuid.isEmpty()) {
            line.recipientName
        } else {
            players.find(line.recipientUuid.toUuid("recipient_uuid"))?.name
        }

    private fun line(
        line: SaidLine,
        recipient: String,
        key: String,
        serverName: String,
        passedOn: Instant,
    ) = ChatLine(
        // The same one when the event comes a second time.
        UUID.nameUUIDFromBytes(key.toByteArray()),
        line.playerUuid.toUuid("player_uuid"),
        line.playerName,
        serverName,
        recipient.ifEmpty { null },
        line.text,
        // The proxy's own clock orders its lines, but may be wrong.
        line.saidAt.toInstant().coerceIn(passedOn.minus(LONGEST_WAY), passedOn),
    )

    private companion object {
        val LONGEST_WAY: Duration = Duration.ofMinutes(1)
    }
}
