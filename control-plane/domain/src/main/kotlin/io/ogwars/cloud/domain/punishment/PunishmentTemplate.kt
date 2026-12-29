package io.ogwars.cloud.domain.punishment

import io.ogwars.cloud.domain.text.FieldText
import io.ogwars.cloud.domain.text.requireTexts
import io.ogwars.cloud.text.TextField
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** What moderators punish with, so the same offence costs everybody the same (D-0364). */
data class PunishmentTemplate(
    val id: UUID,
    /** One per network, whatever its case; also the reason players read. */
    val name: String,
    val kind: PunishmentKind,
    /** Null uses the network's text for the kind. */
    val message: String?,
    /** How long it lasts the first time, the second time and so on; null never ends. Empty for a kick. */
    val steps: List<Duration?>,
) {
    /** Refuses what nobody could punish with, before it is saved. */
    fun requireValid() {
        requireReason(name)
        require(name == name.trim()) { "The name starts or ends with a space" }
        message?.let {
            require(it.isNotBlank()) { "message must not be blank; leave it out for the network's" }
            requireTexts(FieldText("message", kind.textField, it))
        }
        if (kind == PunishmentKind.KICK) {
            require(steps.isEmpty()) { "A kick has no length" }
        } else {
            require(steps.isNotEmpty()) { "A $kind needs at least one length" }
            require(steps.size <= MAX_STEPS) { "At most $MAX_STEPS steps" }
            require(steps.all { it == null || it.isPositive }) { "A punishment must last longer than zero" }
        }
    }

    /** What it gives a player with these [earlier] punishments; those somebody lifted count for nothing. */
    fun next(
        earlier: Collection<Punishment>,
        now: Instant,
    ): Choice {
        val counted = earlier.filter { it.template?.templateId == id && it.lift == null }
        return Choice(this, sentence(counted.size), counted.any { it.isRunning(now) })
    }

    /** What a player gets whom [earlier] punishments by this template did not teach; the last step repeats. */
    internal fun sentence(earlier: Int): Sentence {
        val step = TemplateStep(id, earlier + 1)
        val duration = if (kind == PunishmentKind.KICK) null else steps[earlier.coerceAtMost(steps.lastIndex)]
        return Sentence(kind, name, duration, step)
    }

    private companion object {
        const val MAX_STEPS = 20
    }
}

/** What [template] would give a player now; refused while an earlier one by it is [running]. */
data class Choice(
    val template: PunishmentTemplate,
    val sentence: Sentence,
    val running: Boolean,
)

/** The text that tells players of a punishment of this kind. */
val PunishmentKind.textField: TextField
    get() =
        when (this) {
            PunishmentKind.MUTE -> TextField.MUTE_MESSAGE
            PunishmentKind.KICK -> TextField.PUNISHMENT_KICK_MESSAGE
            PunishmentKind.BAN -> TextField.BAN_MESSAGE
        }
