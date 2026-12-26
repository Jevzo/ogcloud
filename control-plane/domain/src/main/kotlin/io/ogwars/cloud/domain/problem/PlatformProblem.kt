package io.ogwars.cloud.domain.problem

import java.time.Instant

/** What keeps the platform itself from working; the dashboard shows each until it is over (D-0336). */
enum class PlatformProblem {
    /** No controller has been at work lately, so servers neither start nor stop. */
    NO_LEADER,

    /** Not one running server is heard of, so silent ones are left alone for now. */
    HEARTBEATS_STALLED,

    /** A service gave up on a message; the detail names its topic. */
    MESSAGES_LOST,

    /** PostgreSQL's log does not reach the backup target; the detail says why. */
    LOG_NOT_ARCHIVED,

    /** The last base backup failed or is too old; the detail says when the last good one ended. */
    DATABASE_NOT_BACKED_UP,

    /** The same for the copy of the template archives. */
    TEMPLATES_NOT_BACKED_UP,

    /** The copy found none of the archives it had copied before, so the storage was emptied or replaced (D-0298). */
    TEMPLATES_GONE,

    /** A restore brought back rows whose archive no backup had; the detail names the groups. */
    TEMPLATES_LOST,
}

/** [since] is null where nobody knows when it began. */
data class StandingProblem(
    val problem: PlatformProblem,
    val since: Instant?,
    val detail: String,
)
