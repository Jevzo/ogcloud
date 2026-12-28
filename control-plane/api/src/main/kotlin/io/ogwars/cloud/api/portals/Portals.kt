package io.ogwars.cloud.api.portals

import io.ogwars.cloud.api.audit.AuditNotes
import io.ogwars.cloud.api.audit.CurrentActor
import io.ogwars.cloud.api.events.Announcements
import io.ogwars.cloud.api.ingame.InGameEditable
import io.ogwars.cloud.api.web.ApiArea
import io.ogwars.cloud.api.web.REPLACES_ALL
import io.ogwars.cloud.api.web.Requires
import io.ogwars.cloud.api.web.orLeftOut
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.network.RoutingStrategy
import io.ogwars.cloud.domain.portal.Portal
import io.ogwars.cloud.domain.portal.PortalPlace
import io.ogwars.cloud.domain.portal.PortalTarget
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.PortalStore
import io.ogwars.cloud.domain.store.Revisioned
import io.ogwars.cloud.domain.store.requireBackend
import io.ogwars.cloud.domain.user.ApiPermission
import io.ogwars.cloud.text.PortalKind
import io.ogwars.cloud.text.PortalName
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

data class PortalSettings(
    /** One per group, whatever its case. */
    @field:Schema(pattern = PortalName.PATTERN)
    val name: String,
    /** Whoever walks in goes to a server of this group. */
    val targetGroupId: String,
    /** None uses the network's. */
    val routingStrategy: RoutingStrategy?,
)

/** Drawn in game, so it only changes there. */
data class PortalPlaceView(
    val kind: PortalKind,
    val world: String,
    /** The block with its lowest coordinates. */
    val x: Int,
    val y: Int,
    val z: Int,
    /** `#` for a block of portal and `.` for none; the top row first, or the northernmost of an end portal. */
    val rows: List<String>,
)

data class PortalView(
    val id: UUID,
    /** Every server of this group shows the portal. */
    val groupId: String,
    val settings: PortalSettings,
    val place: PortalPlaceView,
    val version: Long,
)

data class UpdatePortalRequest(
    val settings: PortalSettings,
    /** The version read; a stale one is refused with 409 (D-0069). */
    val version: Long,
)

private fun Revisioned<Portal>.toView() =
    PortalView(value.id, value.groupId.value, value.toSettings(), value.place.toView(), revision)

private fun Portal.toSettings() = PortalSettings(name, target.groupId.value, target.routingStrategy)

private fun PortalPlace.toView() = PortalPlaceView(kind, world, x, y, z, shape.rows)

/** A portal as the audit log compares it, its settings by the names the API has for them. */
private data class AuditedPortal(
    val name: String,
    val targetGroupId: String,
    val routingStrategy: RoutingStrategy?,
    val kind: PortalKind,
    val world: String,
    val corner: String,
    val shape: List<String>,
)

const val PORTALS_PATH = "/api/v1/portals"

/** Portals that move players to a group; every change reaches the servers of the portal's group (D-0361). */
@Service
class PortalManagement(
    private val portals: PortalStore,
    private val groups: GroupStore,
    private val announcements: Announcements,
) : InGameEditable<Portal> {
    override val label = "Portal"
    override val path = PORTALS_PATH

    override fun groupOf(item: Portal) = item.groupId

    override fun audited(item: Portal): Any =
        with(item.place) {
            val target = item.target
            AuditedPortal(
                item.name,
                target.groupId.value,
                target.routingStrategy,
                kind,
                world,
                "$x $y $z",
                shape.rows,
            )
        }

    override val unshown = setOf(AuditedPortal::shape.name)

    fun list(groupId: GroupId?): List<Revisioned<Portal>> = groupId?.let(portals::findByGroup) ?: portals.findAll()

    override fun find(id: UUID): Revisioned<Portal>? = portals.find(id)

    override fun create(
        actor: Actor,
        item: Portal,
    ): Revisioned<Portal> {
        portals.create(validated(item, stored = null))
        announcements.portal(actor, item.groupId, item.id)
        return get(item.id)
    }

    override fun update(
        actor: Actor,
        expectedVersion: Long,
        item: Portal,
    ): Revisioned<Portal> {
        portals.update(expectedVersion, validated(item, get(item.id).value))
        announcements.portal(actor, item.groupId, item.id)
        return get(item.id)
    }

    override fun delete(
        actor: Actor,
        id: UUID,
    ) {
        val portal = get(id).value
        portals.delete(id)
        announcements.portal(actor, portal.groupId, id, deleted = true)
    }

    /** Its target counts only when it is a new one: a portal whose group is gone can still be renamed or drawn anew. */
    private fun validated(
        portal: Portal,
        stored: Portal?,
    ): Portal {
        portal.requireValid()
        groups.requireBackend(portal.groupId)
        val target = portal.target.groupId
        if (target != stored?.target?.groupId) groups.requireBackend(target)
        return portal
    }
}

@Tag(name = ApiArea.PORTALS)
@RestController
@RequestMapping(PORTALS_PATH)
class PortalController(
    private val portals: PortalManagement,
    private val actors: CurrentActor,
    private val notes: AuditNotes,
) {
    @Operation(summary = "List the portals")
    @Requires(ApiPermission.PORTALS_READ)
    @GetMapping
    fun list(
        @RequestParam groupId: String?,
    ): List<PortalView> = portals.list(groupId.orLeftOut()?.let(::GroupId)).map { it.toView() }

    @Operation(summary = "Get a portal")
    @Requires(ApiPermission.PORTALS_READ)
    @GetMapping("/{id}")
    fun get(
        @PathVariable id: UUID,
    ): PortalView = portals.get(id).toView()

    @Operation(
        summary = "Change a portal",
        description = "Its place and shape change in game only, where it is made too. $REPLACES_ALL",
    )
    @Requires(ApiPermission.PORTALS_WRITE)
    @PutMapping("/{id}")
    fun update(
        @PathVariable id: UUID,
        @RequestBody request: UpdatePortalRequest,
    ): PortalView {
        val before = portals.get(id).value
        val settings = request.settings
        val target = PortalTarget(GroupId(settings.targetGroupId), settings.routingStrategy)
        return portals
            .update(actors.current(), request.version, before.copy(name = settings.name, target = target))
            .toView()
            .also { notes.changed(before.toSettings(), it.settings) }
    }

    @Operation(summary = "Delete a portal")
    @Requires(ApiPermission.PORTALS_WRITE)
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(
        @PathVariable id: UUID,
    ) = portals.delete(actors.current(), id)
}
