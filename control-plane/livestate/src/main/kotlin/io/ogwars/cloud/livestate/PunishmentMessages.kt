package io.ogwars.cloud.livestate

import io.ogwars.cloud.contracts.node.v1.CustomPunishment
import io.ogwars.cloud.contracts.node.v1.PunishmentStep
import io.ogwars.cloud.contracts.toTimestamp
import io.ogwars.cloud.domain.punishment.Punishment
import io.ogwars.cloud.domain.punishment.PunishmentTemplate
import io.ogwars.cloud.domain.punishment.Sentence
import java.time.Duration
import com.google.protobuf.Duration as ProtoDuration
import io.ogwars.cloud.contracts.events.v1.Punishment as PunishmentMessage
import io.ogwars.cloud.contracts.node.v1.PunishmentTemplate as PunishmentTemplateMessage

fun Punishment.toProto(): PunishmentMessage =
    PunishmentMessage
        .newBuilder()
        .setNumber(number)
        .setKind(kind.toProto())
        .setReason(reason)
        .setMessage(message.orEmpty())
        .setIssuedAt(issuedAt.toTimestamp())
        .setModerator(issuedBy.name.orEmpty())
        .setStep(template?.step ?: 0)
        .apply {
            this@toProto.endsAt?.let { setEndsAt(it.toTimestamp()) }
            this@toProto.lift?.let { setLiftedAt(it.at.toTimestamp()) }
        }.build()

fun PunishmentTemplate.toProto(): PunishmentTemplateMessage =
    PunishmentTemplateMessage
        .newBuilder()
        .setTemplateId(id.toString())
        .setName(name)
        .setKind(kind.toProto())
        .addAllSteps(steps.map(::stepOf))
        .build()

private fun stepOf(length: Duration?): PunishmentStep =
    PunishmentStep
        .newBuilder()
        .apply { length?.let { setDuration(ProtoDuration.newBuilder().setSeconds(it.toSeconds())) } }
        .build()

/** Throws IllegalArgumentException for an unknown kind, a length no punishment has or an unreadable reason. */
fun CustomPunishment.toDomain(): Sentence =
    Sentence(kind.toDomain(), reason, if (hasDuration()) Duration.ofSeconds(duration.seconds) else null)
        .also(Sentence::requireValid)
