package io.ogwars.cloud.livestate

import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.job.JobState
import io.ogwars.cloud.domain.moderation.CaseOutcome
import io.ogwars.cloud.domain.moderation.CaseState
import io.ogwars.cloud.domain.network.RoutingStrategy
import io.ogwars.cloud.domain.punishment.PunishmentKind
import io.ogwars.cloud.domain.scaling.ScalingAction
import io.ogwars.cloud.domain.server.GameState
import io.ogwars.cloud.domain.server.ServerState
import io.ogwars.cloud.text.PortalKind
import io.ogwars.cloud.contracts.events.v1.CaseOutcome as ProtoCaseOutcome
import io.ogwars.cloud.contracts.events.v1.CaseState as ProtoCaseState
import io.ogwars.cloud.contracts.events.v1.GameState as ProtoGameState
import io.ogwars.cloud.contracts.events.v1.GroupType as ProtoGroupType
import io.ogwars.cloud.contracts.events.v1.JobState as ProtoJobState
import io.ogwars.cloud.contracts.events.v1.PunishmentKind as ProtoPunishmentKind
import io.ogwars.cloud.contracts.events.v1.RoutingStrategy as ProtoRoutingStrategy
import io.ogwars.cloud.contracts.events.v1.ScalingAction as ProtoScalingAction
import io.ogwars.cloud.contracts.events.v1.ServerState as ProtoServerState
import io.ogwars.cloud.contracts.node.v1.PortalKind as ProtoPortalKind

// Domain enums and their Protobuf twins share names after the proto prefix (buf's ENUM_VALUE_PREFIX rule).

fun GroupType.toProto(): ProtoGroupType = ProtoGroupType.valueOf("GROUP_TYPE_$name")

fun ServerState.toProto(): ProtoServerState = ProtoServerState.valueOf("SERVER_STATE_$name")

fun RoutingStrategy.toProto(): ProtoRoutingStrategy = ProtoRoutingStrategy.valueOf("ROUTING_STRATEGY_$name")

fun JobState.toProto(): ProtoJobState = ProtoJobState.valueOf("JOB_STATE_$name")

fun ScalingAction.toProto(): ProtoScalingAction = ProtoScalingAction.valueOf("SCALING_ACTION_$name")

fun PortalKind.toProto(): ProtoPortalKind = ProtoPortalKind.valueOf("PORTAL_KIND_$name")

fun PunishmentKind.toProto(): ProtoPunishmentKind = ProtoPunishmentKind.valueOf("PUNISHMENT_KIND_$name")

fun CaseState.toProto(): ProtoCaseState = ProtoCaseState.valueOf("CASE_STATE_$name")

fun CaseOutcome.toProto(): ProtoCaseOutcome = ProtoCaseOutcome.valueOf("CASE_OUTCOME_$name")

/** Servers without a game state map to UNSPECIFIED. */
fun GameState?.toProto(): ProtoGameState =
    this?.let { ProtoGameState.valueOf("GAME_STATE_$name") } ?: ProtoGameState.GAME_STATE_UNSPECIFIED

fun ProtoGroupType.toDomain(): GroupType = domainEnum(name, "GROUP_TYPE_")

fun ProtoServerState.toDomain(): ServerState = domainEnum(name, "SERVER_STATE_")

fun ProtoJobState.toDomain(): JobState = domainEnum(name, "JOB_STATE_")

fun ProtoScalingAction.toDomain(): ScalingAction = domainEnum(name, "SCALING_ACTION_")

/** UNSPECIFIED means the network's default strategy. */
fun ProtoRoutingStrategy.toDomain(): RoutingStrategy? =
    if (this ==
        ProtoRoutingStrategy.ROUTING_STRATEGY_UNSPECIFIED
    ) {
        null
    } else {
        domainEnum<RoutingStrategy>(name, "ROUTING_STRATEGY_")
    }

/** UNSPECIFIED means the server has no game state. */
fun ProtoGameState.toDomain(): GameState? =
    if (this ==
        ProtoGameState.GAME_STATE_UNSPECIFIED
    ) {
        null
    } else {
        domainEnum<GameState>(name, "GAME_STATE_")
    }

/** An in-game admin's server names the kind, so another one is refused like any other bad value. */
fun ProtoPortalKind.toDomain(): PortalKind =
    requireNotNull(PortalKind.entries.find { it.toProto() == this }) { "No portal is of the kind $name" }

/** As with portals, an in-game admin's server names it. */
fun ProtoPunishmentKind.toDomain(): PunishmentKind =
    requireNotNull(PunishmentKind.entries.find { it.toProto() == this }) { "No punishment is of the kind $name" }

/** As with punishments, an in-game moderator's proxy names it. */
fun ProtoCaseOutcome.toDomain(): CaseOutcome =
    requireNotNull(CaseOutcome.entries.find { it.toProto() == this }) { "No case ends as $name" }

/** Unknown or unspecified values are errors: they come from a newer or broken writer. */
private inline fun <reified E : Enum<E>> domainEnum(
    protoName: String,
    prefix: String,
): E =
    enumValues<E>().find { prefix + it.name == protoName }
        ?: throw IllegalStateException("No ${E::class.simpleName} for Protobuf value $protoName")
