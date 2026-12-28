package io.ogwars.cloud.node.core.moderation

import io.ogwars.cloud.contracts.events.v1.NetworkSettingsUpdated
import io.ogwars.cloud.contracts.events.v1.Punishment
import io.ogwars.cloud.contracts.events.v1.PunishmentKind
import io.ogwars.cloud.contracts.events.v1.PunishmentSettings
import io.ogwars.cloud.contracts.toTimestamp
import java.time.Duration
import java.time.Instant

/** A punishment given at [at]; a null [length] never ends. */
fun punishment(
    kind: PunishmentKind,
    at: Instant,
    length: Duration?,
    number: Long = 1042,
    change: Punishment.Builder.() -> Unit = {},
): Punishment =
    Punishment
        .newBuilder()
        .setNumber(number)
        .setKind(kind)
        .setReason("Spam")
        .setModerator("Alex")
        .setIssuedAt(at.toTimestamp())
        .apply { length?.let { setEndsAt(at.plus(it).toTimestamp()) } }
        .apply(change)
        .build()

/** Settings whose texts show every placeholder their kind has. */
fun moderationSettings(version: Long): NetworkSettingsUpdated =
    NetworkSettingsUpdated
        .newBuilder()
        .setVersion(version)
        .setDefaultGroupId("lobby")
        .setPunishments(
            PunishmentSettings
                .newBuilder()
                .setMuteMessage("<red>{name} is muted for {reason} until {until}, {left} left")
                .setKickMessage("<red>{name} was kicked for {reason} by {moderator}")
                .setBanMessage("<red>{name} is banned for {reason} until {until}, {left} left, #{id}")
                .setPermanentText("<bold>for ever")
                .setTimeZone("Europe/Vienna")
                .setDatePattern("dd.MM.yyyy HH:mm")
                .addMutedCommands("helpop")
                .addMutedCommands("chat:shout"),
        ).build()
