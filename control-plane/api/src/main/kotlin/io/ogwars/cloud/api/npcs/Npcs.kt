package io.ogwars.cloud.api.npcs

import io.ogwars.cloud.api.audit.AuditNotes
import io.ogwars.cloud.api.audit.CurrentActor
import io.ogwars.cloud.api.events.Announcements
import io.ogwars.cloud.api.web.ApiArea
import io.ogwars.cloud.api.web.REPLACES_ALL
import io.ogwars.cloud.api.web.Requires
import io.ogwars.cloud.api.web.orLeftOut
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.common.IdGenerator
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.network.RoutingStrategy
import io.ogwars.cloud.domain.npc.Location
import io.ogwars.cloud.domain.npc.Npc
import io.ogwars.cloud.domain.npc.NpcAction
import io.ogwars.cloud.domain.npc.NpcSkin
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.NpcStore
import io.ogwars.cloud.domain.store.Revisioned
import io.ogwars.cloud.domain.user.ApiPermission
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

data class LocationView(
    val world: String,
    val x: Double,
    val y: Double,
    val z: Double,
    val yaw: Float,
    val pitch: Float,
)

data class SkinView(
    val texture: String,
    val signature: String,
)

/** Sends the clicking player to a group; no routing strategy uses the network's. */
data class TransferActionView(
    val groupId: String,
    val routingStrategy: RoutingStrategy?,
)

data class NpcSettings(
    /** Every server of this group shows the NPC. */
    val groupId: String,
    val location: LocationView,
    /** In the tag format (D-0200); `{players}` and `{servers}` show the live counts of the click target's group. */
    val title: String,
    val subtitle: String,
    val skin: SkinView?,
    val lookAtPlayers: Boolean,
    val leftClick: TransferActionView?,
    val rightClick: TransferActionView?,
) {
    fun toDomain(id: UUID) =
        Npc(
            id,
            GroupId(groupId),
            Location(location.world, location.x, location.y, location.z, location.yaw, location.pitch),
            title,
            subtitle,
            skin?.let { NpcSkin(it.texture, it.signature) },
            lookAtPlayers,
            leftClick?.toDomain(),
            rightClick?.toDomain(),
        )

    private fun TransferActionView.toDomain() = NpcAction.Transfer(GroupId(groupId), routingStrategy)
}

data class NpcView(
    val id: UUID,
    val settings: NpcSettings,
    val version: Long,
)

data class UpdateNpcRequest(
    val settings: NpcSettings,
    /** The version read; a stale one is refused with 409 (D-0069). */
    val version: Long,
)

private fun Revisioned<Npc>.toView() = NpcView(value.id, value.toSettings(), revision)

internal fun Npc.toSettings() =
    NpcSettings(
        groupId.value,
        LocationView(location.world, location.x, location.y, location.z, location.yaw, location.pitch),
        title,
        subtitle,
        skin?.let { SkinView(it.texture, it.signature) },
        lookAtPlayers,
        leftClick?.toView(),
        rightClick?.toView(),
    )

private fun NpcAction.toView() =
    when (this) {
        is NpcAction.Transfer -> TransferActionView(groupId.value, routingStrategy)
    }

const val NPCS_PATH = "/api/v1/npcs"

/** Managed NPCs; every change reaches the servers of the affected groups (D-0104). */
@Service
class NpcManagement(
    private val npcs: NpcStore,
    private val groups: GroupStore,
    private val announcements: Announcements,
    private val ids: IdGenerator,
) {
    fun list(groupId: GroupId?): List<Revisioned<Npc>> = groupId?.let(npcs::findByGroup) ?: npcs.findAll()

    fun find(id: UUID): Revisioned<Npc>? = npcs.find(id)

    fun get(id: UUID): Revisioned<Npc> = find(id) ?: throw NoSuchElementException("NPC $id does not exist")

    fun create(
        actor: Actor,
        settings: NpcSettings,
    ): Revisioned<Npc> = create(actor, settings.toDomain(ids.next()))

    /** Saves [npc] under its own id, so a redelivered in-game create cannot add a second NPC. */
    fun create(
        actor: Actor,
        npc: Npc,
    ): Revisioned<Npc> {
        npcs.create(validated(npc))
        announcements.npc(actor, npc.groupId, npc.id)
        return get(npc.id)
    }

    /** Only against the version the caller read, so nobody's edit undoes another's unseen (D-0331). */
    fun update(
        actor: Actor,
        expectedVersion: Long,
        npc: Npc,
    ): Revisioned<Npc> {
        val previous = get(npc.id).value
        npcs.update(expectedVersion, validated(npc))
        // Moved to another group: the old group's servers drop it.
        if (previous.groupId != npc.groupId) announcements.npc(actor, previous.groupId, npc.id, deleted = true)
        announcements.npc(actor, npc.groupId, npc.id)
        return get(npc.id)
    }

    fun delete(
        actor: Actor,
        id: UUID,
    ) {
        val npc = get(id).value
        npcs.delete(id)
        announcements.npc(actor, npc.groupId, id, deleted = true)
    }

    private fun validated(npc: Npc): Npc {
        npc.requireValid()
        val targets =
            listOfNotNull(npc.leftClick, npc.rightClick).map { action ->
                when (action) {
                    is NpcAction.Transfer -> action.groupId
                }
            }
        (listOf(npc.groupId) + targets).forEach {
            val group = groups.find(it) ?: throw IllegalArgumentException("Group $it does not exist")
            group.value.requireBackend()
        }
        return npc
    }
}

@Tag(name = ApiArea.NPCS)
@RestController
@RequestMapping(NPCS_PATH)
class NpcController(
    private val npcs: NpcManagement,
    private val actors: CurrentActor,
    private val notes: AuditNotes,
) {
    @Operation(summary = "List the NPCs")
    @Requires(ApiPermission.NPCS_READ)
    @GetMapping
    fun list(
        @RequestParam groupId: String?,
    ): List<NpcView> = npcs.list(groupId.orLeftOut()?.let(::GroupId)).map { it.toView() }

    @Operation(summary = "Get an NPC")
    @Requires(ApiPermission.NPCS_READ)
    @GetMapping("/{id}")
    fun get(
        @PathVariable id: UUID,
    ): NpcView = npcs.get(id).toView()

    @Operation(summary = "Create an NPC")
    @Requires(ApiPermission.NPCS_WRITE)
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun create(
        @RequestBody settings: NpcSettings,
    ): NpcView = npcs.create(actors.current(), settings).toView().also { notes.target(it.id) }

    @Operation(summary = "Change an NPC", description = REPLACES_ALL)
    @Requires(ApiPermission.NPCS_WRITE)
    @PutMapping("/{id}")
    fun update(
        @PathVariable id: UUID,
        @RequestBody request: UpdateNpcRequest,
    ): NpcView {
        val before = npcs.get(id).toView()
        return npcs
            .update(actors.current(), request.version, request.settings.toDomain(id))
            .toView()
            .also { notes.changed(before.settings, it.settings) }
    }

    @Operation(summary = "Delete an NPC")
    @Requires(ApiPermission.NPCS_WRITE)
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(
        @PathVariable id: UUID,
    ) = npcs.delete(actors.current(), id)
}
