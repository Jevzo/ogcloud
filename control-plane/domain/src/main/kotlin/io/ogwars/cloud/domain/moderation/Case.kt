package io.ogwars.cloud.domain.moderation

import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.punishment.Moderator
import java.time.Instant
import java.util.UUID

enum class CaseState {
    OPEN,

    /** Somebody works on it. */
    TAKEN,
    CLOSED,
}

enum class CaseOutcome {
    PUNISHED,

    /** Dealt with in another way. */
    HANDLED,
    NOTHING_FOUND,
}

/** Who works on a case, whether in game or at the dashboard: [player] is the account they play with, if one is linked. */
data class CaseHolder(
    val who: Moderator,
    val player: UUID?,
) {
    fun isSameAs(other: CaseHolder) = who.actor == other.who.actor || (player != null && player == other.player)
}

data class CaseClosing(
    val at: Instant,
    val by: Moderator,
    val outcome: CaseOutcome,
)

/** What players reported about one of them, until somebody closes it; later reports open another one (D-0363). */
data class Case(
    val id: UUID,
    /** What people call it. */
    val number: Long,
    val openedAt: Instant,
    val playerUuid: UUID,
    /** Their name today. */
    val playerName: String,
    val holder: CaseHolder?,
    val takenAt: Instant?,
    val closing: CaseClosing?,
    val reports: Int,
    /** Each once, the first one reported first. */
    val reasons: List<String>,
    val version: Long,
) {
    val state: CaseState
        get() =
            when {
                closing != null -> CaseState.CLOSED
                holder != null -> CaseState.TAKEN
                else -> CaseState.OPEN
            }

    fun isHeldBy(who: CaseHolder): Boolean = holder?.isSameAs(who) == true
}

data class CaseReport(
    val id: UUID,
    val caseId: UUID,
    /** Null once they were erased, as is their name, and where no player reported: a chat rule punished, or a plugin did. */
    val reporterUuid: UUID?,
    val reporterName: String?,
    val reason: String,
    val reportedAt: Instant,
    /** What was written around it is only collected some seconds later. */
    val chatAdded: Boolean,
    /** What the player tried to write when a chat rule punished them for it (D-0366). */
    val heldBack: String? = null,
    /** The group whose server's plugin reported the player (D-0364). */
    val pluginGroup: String? = null,
)

/** So many different reasons a group's plugins may add to one case, so none of them floods the team. */
const val MAX_PLUGIN_REPORTS = 10

data class CaseComment(
    val id: UUID,
    val caseId: UUID,
    /** A [TeamText]. */
    val text: String,
    val writtenBy: Moderator,
    val writtenAt: Instant,
)

/** Which cases to list; null takes all. */
data class CaseFilter(
    val states: Set<CaseState> = CaseState.entries.toSet(),
    val playerUuid: UUID? = null,
    /** How the names of the reported begin, whatever the case. */
    val namePrefix: String? = null,
    val heldBy: CaseHolder? = null,
    val closedBy: Actor? = null,
    /** Whoever asks must not learn of cases about themselves. */
    val notAbout: UUID? = null,
)
