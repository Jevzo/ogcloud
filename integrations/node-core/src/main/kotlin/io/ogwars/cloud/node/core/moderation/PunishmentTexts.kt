package io.ogwars.cloud.node.core.moderation

import io.ogwars.cloud.contracts.events.v1.Punishment
import io.ogwars.cloud.contracts.events.v1.PunishmentKind
import io.ogwars.cloud.contracts.toInstant
import io.ogwars.cloud.node.core.state.NetworkState
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.text.StoredTexts
import io.ogwars.cloud.node.core.text.timeSpan
import io.ogwars.cloud.text.Placeholders
import io.ogwars.cloud.text.RichText
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Whether it still keeps its player from writing or joining. */
fun Punishment.runsAt(now: Instant): Boolean = !hasLiftedAt() && (!hasEndsAt() || endsAt.toInstant().isAfter(now))

/** What punishments read like in game, in the network's words, time zone and way to write a date (D-0364). */
class PunishmentTexts(
    private val messages: Messages,
    private val texts: StoredTexts,
    private val network: NetworkState,
    private val clock: Clock,
) {
    private val settings get() = network.settings.punishments

    /** What the punished player reads: the text of the punishment's template, or else the network's. */
    fun of(
        punishment: Punishment,
        playerName: String,
    ): RichText {
        val source = punishment.message.ifEmpty { networksText(punishment.kind) }
        return texts.parse(source.ifEmpty { REASON_ALONE }).insert(
            mapOf(
                Placeholders.NAME to RichText.plain(playerName),
                Placeholders.REASON to RichText.plain(punishment.reason),
                Placeholders.ID to RichText.plain(punishment.number.toString()),
                Placeholders.MODERATOR to moderator(punishment),
                Placeholders.UNTIL to end(punishment) { RichText.plain(date(it)) },
                Placeholders.LEFT to end(punishment) { messages.timeSpan(until(clock.instant(), it)) },
            ),
        )
    }

    /** For whoever writes before their server knows whether they are muted. */
    fun notKnownYet(): RichText = messages.text(Message.PUNISHMENT_NOT_KNOWN_YET)

    /** How long it was given for; the network's word for what never ends. */
    fun length(punishment: Punishment): RichText =
        end(punishment) { messages.timeSpan(until(punishment.issuedAt.toInstant(), it)) }

    /** The length of a template's step, which has none when it never ends. */
    fun length(duration: Duration?): RichText = duration?.let(messages::timeSpan) ?: permanent()

    /** Who decided it, as far as that is still known. */
    fun moderator(punishment: Punishment): RichText =
        punishment.moderator.ifEmpty { null }?.let(RichText::plain) ?: messages.text(Message.PUNISHMENT_BY_NOBODY)

    // Nothing of the network is known yet when a server admits players before its first Welcome.
    fun date(at: Instant): String =
        DateTimeFormatter
            .ofPattern(settings.datePattern.ifEmpty { "yyyy-MM-dd HH:mm" }, Locale.ENGLISH)
            .withZone(ZoneId.of(settings.timeZone.ifEmpty { "UTC" }))
            .format(at)

    private fun networksText(kind: PunishmentKind): String =
        when (kind) {
            PunishmentKind.PUNISHMENT_KIND_MUTE -> settings.muteMessage
            PunishmentKind.PUNISHMENT_KIND_KICK -> settings.kickMessage
            PunishmentKind.PUNISHMENT_KIND_BAN -> settings.banMessage
            PunishmentKind.PUNISHMENT_KIND_UNSPECIFIED, PunishmentKind.UNRECOGNIZED -> ""
        }

    private fun end(
        punishment: Punishment,
        text: (Instant) -> RichText,
    ): RichText = if (punishment.hasEndsAt()) text(punishment.endsAt.toInstant()) else permanent()

    private fun permanent(): RichText =
        settings.permanentText.ifEmpty { null }?.let(texts::parse) ?: messages.text(Message.PUNISHMENT_PERMANENT)

    private fun until(
        from: Instant,
        to: Instant,
    ): Duration = Duration.between(from, to).coerceAtLeast(Duration.ZERO)

    private companion object {
        const val REASON_ALONE = "{${Placeholders.REASON}}"
    }
}
