package io.ogwars.cloud.domain.punishment

import io.ogwars.cloud.domain.audit.Actor
import java.time.Duration
import java.time.Instant
import java.util.UUID

enum class PunishmentKind {
    /** The player cannot write. */
    MUTE,
    KICK,

    /** The player cannot join. */
    BAN,
}

/** Who punished somebody, and what players and other moderators call them; null once that person was erased (D-0049). */
data class Moderator(
    val actor: Actor,
    val name: String?,
)

/** A punishment as somebody orders it. */
data class Sentence(
    val kind: PunishmentKind,
    /** What players read; a template's name. */
    val reason: String,
    /** Null never ends; a kick has none. */
    val duration: Duration?,
    val template: TemplateStep? = null,
) {
    init {
        require(duration == null || duration.isPositive) { "A punishment must last longer than zero" }
        require(kind != PunishmentKind.KICK || duration == null) { "A kick has no length" }
    }

    /** Refuses a reason nobody could read, before it is stored. */
    fun requireValid() = requireReason(reason)
}

/** Which time a player was punished by a template, from 1. */
data class TemplateStep(
    val templateId: UUID,
    val step: Int,
)

/** An end before its time, by whom. */
data class Lift(
    val at: Instant,
    val by: Moderator,
)

data class Punishment(
    val id: UUID,
    /** What people call it. */
    val number: Long,
    val playerUuid: UUID,
    /** Their name today; null once they were erased, which a running mute or ban outlives (D-0365). */
    val playerName: String?,
    val kind: PunishmentKind,
    val reason: String,
    /** Its template's own text; null for the network's. */
    val message: String?,
    val template: TemplateStep?,
    val issuedAt: Instant,
    val issuedBy: Moderator,
    /** Null never ends; a kick is over at once. */
    val endsAt: Instant?,
    val lift: Lift?,
    /** The case it was given in, if there was one (D-0363). */
    val caseId: UUID? = null,
) {
    fun isRunning(now: Instant): Boolean =
        kind != PunishmentKind.KICK && lift == null && (endsAt == null || now < endsAt)
}

/** The one of [kind] that counts at [now], several may run: the one that ends last. */
fun Collection<Punishment>.inForce(
    kind: PunishmentKind,
    now: Instant,
): Punishment? = filter { it.kind == kind && it.isRunning(now) }.maxByOrNull { it.endsAt ?: Instant.MAX }

/** Which punishments to list; null takes all. */
data class PunishmentFilter(
    val playerUuid: UUID? = null,
    val kind: PunishmentKind? = null,
    /** True for those that still run, false for those that are over. */
    val running: Boolean? = null,
    /** Who gave or lifted them. */
    val moderator: Actor? = null,
    /** How the names of the punished begin, whatever the case. */
    val namePrefix: String? = null,
    /** Given in this case (D-0363). */
    val caseId: UUID? = null,
)

internal fun requireReason(reason: String) {
    require(reason.isNotBlank()) { "The reason is empty" }
    require(reason.length <= MAX_REASON) { "The reason is longer than $MAX_REASON characters" }
    require(reason.none { it.isISOControl() || it == LEGACY_CODE }) {
        "The reason holds a control character or '$LEGACY_CODE'"
    }
}

/** Fits a line of chat and the box of the disconnect screen. */
const val MAX_REASON = 200
private const val LEGACY_CODE = '§'
