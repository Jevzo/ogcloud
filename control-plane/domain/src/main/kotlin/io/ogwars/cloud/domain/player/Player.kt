package io.ogwars.cloud.domain.player

import io.ogwars.cloud.domain.permission.PlayerRank
import java.time.Instant
import java.util.UUID

data class Player(
    val uuid: UUID,
    val name: String,
    val rank: PlayerRank,
    /** Bumped on every change to what nodes know of them, so those can drop stale updates. */
    val rankVersion: Long,
    val firstSeenAt: Instant,
    /** When they joined last, or left after that. */
    val lastSeenAt: Instant,
    /** A moderator may want no new reports in their chat (D-0363). */
    val reportNotices: Boolean = true,
    /** Since when only the team sees them in game, for as long as their rank allows it (D-0363). */
    val hiddenSince: Instant? = null,
) {
    val hidden: Boolean get() = hiddenSince != null
}
