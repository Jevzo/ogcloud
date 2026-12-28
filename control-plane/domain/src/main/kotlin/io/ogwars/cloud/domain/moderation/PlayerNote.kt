package io.ogwars.cloud.domain.moderation

import io.ogwars.cloud.domain.punishment.Moderator
import java.time.Instant
import java.util.UUID

/** What one moderator tells the others about a player, who never sees it (D-0363). */
data class PlayerNote(
    val id: UUID,
    val playerUuid: UUID,
    val text: String,
    val writtenBy: Moderator,
    val writtenAt: Instant,
) {
    /** Refuses a text nobody could read, before it is stored. */
    fun requireValid() {
        require(text.isNotBlank()) { "The note is empty" }
        require(text.length <= MAX_LENGTH) { "The note is longer than $MAX_LENGTH characters" }
        require(text.none { it.isISOControl() && it !in LAYOUT }) { "The note holds a control character" }
    }

    companion object {
        const val MAX_LENGTH = 2_000
        private const val LAYOUT = "\n\t"
    }
}
