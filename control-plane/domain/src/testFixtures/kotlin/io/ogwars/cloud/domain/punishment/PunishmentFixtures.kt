package io.ogwars.cloud.domain.punishment

import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.server.T0
import java.time.Duration
import java.time.Instant
import java.util.UUID

val MODERATOR = Moderator(Actor.system("test"), "Alex")

/** Given at [T0]; without an end it never ends. */
fun punishment(
    kind: PunishmentKind = PunishmentKind.MUTE,
    endsAt: Instant? = null,
    playerUuid: UUID = UUID(0, 1),
    lift: Lift? = null,
    message: String? = null,
) = Punishment(
    id = UUID(0, 1042),
    number = 1042,
    playerUuid = playerUuid,
    playerName = "Steve",
    kind = kind,
    reason = "Spam",
    message = message,
    template = TemplateStep(UUID(0, 7), step = 2),
    issuedAt = T0,
    issuedBy = MODERATOR,
    endsAt = endsAt,
    lift = lift,
)

fun punishmentTemplate(
    name: String = "Chat spam",
    kind: PunishmentKind = PunishmentKind.MUTE,
    steps: List<Duration?> = listOf(Duration.ofHours(1), Duration.ofDays(1), null),
    message: String? = null,
    id: UUID = UUID(0, 7),
) = PunishmentTemplate(id, name, kind, message, steps)
