package io.ogwars.cloud.portal

import io.ogwars.cloud.contracts.node.v1.Portal
import io.ogwars.cloud.contracts.node.v1.PortalPlace
import io.ogwars.cloud.text.PortalKind
import io.ogwars.cloud.text.PortalShape
import io.ogwars.cloud.contracts.node.v1.PortalKind as KindMessage

private val KINDS =
    mapOf(
        PortalKind.NETHER_X to KindMessage.PORTAL_KIND_NETHER_X,
        PortalKind.NETHER_Z to KindMessage.PORTAL_KIND_NETHER_Z,
        PortalKind.END to KindMessage.PORTAL_KIND_END,
    )

/** The blocks a record describes; null for a kind this version does not know. */
internal fun Portal.surface(): PortalSurface? {
    val kind = KINDS.entries.firstOrNull { it.value == place.kind }?.key ?: return null
    return PortalShape(place.rowsList).surface(kind, place.world, BlockPosition(place.x, place.y, place.z))
}

internal fun PortalSurface.toPlace(): PortalPlace =
    PortalPlace
        .newBuilder()
        .setKind(KINDS.getValue(kind))
        .setWorld(world)
        .setX(corner.x)
        .setY(corner.y)
        .setZ(corner.z)
        .addAllRows(shape.rows)
        .build()
