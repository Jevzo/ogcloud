package io.ogwars.cloud.domain.moderation

import io.ogwars.cloud.domain.punishment.Moderator
import java.time.Instant
import java.util.UUID

/** What one moderator tells the others about a player, who is not told of it (D-0363). */
data class PlayerNote(
    val id: UUID,
    val playerUuid: UUID,
    /** A [TeamText]. */
    val text: String,
    val writtenBy: Moderator,
    val writtenAt: Instant,
)
