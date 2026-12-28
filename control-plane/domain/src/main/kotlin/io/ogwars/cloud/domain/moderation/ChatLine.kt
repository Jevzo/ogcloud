package io.ogwars.cloud.domain.moderation

import java.time.Instant
import java.util.UUID

/** What a player wrote, remembered for 15 minutes and then only where a report copied it (D-0365). */
data class ChatLine(
    val id: UUID,
    /** As players know the server, e.g. lobby-789abc. */
    val serverName: String,
    val playerUuid: UUID,
    val playerName: String,
    /** Whom a private message went to; null for what everybody on the server could read. */
    val recipientName: String?,
    val text: String,
    val saidAt: Instant,
)
