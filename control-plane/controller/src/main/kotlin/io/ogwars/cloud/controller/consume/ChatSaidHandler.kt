package io.ogwars.cloud.controller.consume

import io.ogwars.cloud.contracts.events.v1.ChatSaid
import io.ogwars.cloud.contracts.events.v1.SaidLine
import io.ogwars.cloud.contracts.toInstant
import io.ogwars.cloud.domain.common.compactHex
import io.ogwars.cloud.domain.moderation.ChatLine
import io.ogwars.cloud.domain.store.ChatMemory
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
    private val memory: ChatMemory,
    private val clock: Clock,
) {
    fun handle(said: ChatSaid) {
        val server = said.serverId.toUuid("server_id")
        val name = servers.get(server)?.value?.displayName ?: server.compactHex()
        val passedOn = said.metadata.occurredAt.toInstant()
        val lines =
            said.linesList.mapIndexed {
                index,
                line,
                ->
                line(line, "${said.metadata.eventId}/$index", name, passedOn)
            }
        memory.remember(server, lines, clock.instant())
    }

    private fun line(
        line: SaidLine,
        key: String,
        serverName: String,
        passedOn: Instant,
    ) = ChatLine(
        // The same one when the event comes a second time.
        UUID.nameUUIDFromBytes(key.toByteArray()),
        serverName,
        line.playerUuid.toUuid("player_uuid"),
        line.playerName,
        line.recipientName.ifEmpty { null },
        line.text,
        // The proxy's own clock orders its lines, but may be wrong.
        line.saidAt.toInstant().coerceIn(passedOn.minus(LONGEST_WAY), passedOn),
    )

    private companion object {
        val LONGEST_WAY: Duration = Duration.ofMinutes(1)
    }
}
