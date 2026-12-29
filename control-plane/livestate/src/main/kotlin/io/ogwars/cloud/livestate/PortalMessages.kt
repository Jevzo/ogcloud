package io.ogwars.cloud.livestate

import io.ogwars.cloud.contracts.node.v1.PortalPatch
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.portal.Portal
import io.ogwars.cloud.domain.portal.PortalPlace
import io.ogwars.cloud.domain.portal.PortalTarget
import io.ogwars.cloud.text.PortalShape
import java.util.UUID
import io.ogwars.cloud.contracts.node.v1.Portal as PortalMessage
import io.ogwars.cloud.contracts.node.v1.PortalPlace as PortalPlaceMessage
import io.ogwars.cloud.contracts.node.v1.PortalTarget as PortalTargetMessage

fun Portal.toProto(): PortalMessage =
    PortalMessage
        .newBuilder()
        .setPortalId(id.toString())
        .setGroupId(groupId.value)
        .setName(name)
        .setPlace(place.toProto())
        .setTarget(target.toProto())
        .build()

/** Throws IllegalArgumentException for a malformed id, group or kind. */
fun PortalMessage.toDomain(): Portal =
    Portal(UUID.fromString(portalId), GroupId(groupId), name, place.toDomain(), target.toDomain())

/** [portal] with what this patch names; the rest stays as stored. */
fun PortalPatch.applyTo(portal: Portal): Portal =
    portal.copy(
        name = if (hasName()) name else portal.name,
        place = if (hasPlace()) place.toDomain() else portal.place,
        target = if (hasTarget()) target.toDomain() else portal.target,
    )

private fun PortalPlace.toProto() =
    PortalPlaceMessage
        .newBuilder()
        .setKind(kind.toProto())
        .setWorld(world)
        .setX(x)
        .setY(y)
        .setZ(z)
        .addAllRows(shape.rows)

private fun PortalPlaceMessage.toDomain() = PortalPlace(kind.toDomain(), world, x, y, z, PortalShape(rowsList.toList()))

private fun PortalTarget.toProto() =
    PortalTargetMessage
        .newBuilder()
        .setGroupId(groupId.value)
        .apply { this@toProto.routingStrategy?.let { setRoutingStrategy(it.toProto()) } }

private fun PortalTargetMessage.toDomain() = PortalTarget(GroupId(groupId), routingStrategy.toDomain())
