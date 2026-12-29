package io.ogwars.cloud.portal

import io.ogwars.cloud.contracts.PermissionNodes
import io.ogwars.cloud.contracts.events.v1.GroupType
import io.ogwars.cloud.contracts.node.v1.Portal
import io.ogwars.cloud.contracts.node.v1.PortalChangeRequest
import io.ogwars.cloud.contracts.node.v1.PortalPatch
import io.ogwars.cloud.contracts.node.v1.PortalPlace
import io.ogwars.cloud.contracts.node.v1.PortalTarget
import io.ogwars.cloud.node.core.command.Argument
import io.ogwars.cloud.node.core.command.BackendCommand
import io.ogwars.cloud.node.core.command.EditCommands
import io.ogwars.cloud.node.core.command.Invocation
import io.ogwars.cloud.node.core.command.Subcommand
import io.ogwars.cloud.node.core.command.say
import io.ogwars.cloud.node.core.command.typed
import io.ogwars.cloud.node.core.query.NodeQueries
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.world.PlayerPlaces
import io.ogwars.cloud.text.PortalKind
import io.ogwars.cloud.text.PortalName
import java.util.Locale
import java.util.UUID

/**
 * `/ogcloud portal ...` on a backend (D-0361): an admin paints a portal with the [wands], and the API saves it for the
 * whole group. Portals go by their names, or by looking at one.
 */
class PortalCommands(
    private val hub: PortalHub<*>,
    private val wands: PortalWands<*>,
    private val messages: Messages,
    private val groupId: String,
    private val places: PlayerPlaces,
    private val queries: NodeQueries,
    private val giveWand: (UUID) -> Unit,
    private val send: (PortalChangeRequest.Builder) -> Boolean,
) {
    private val edits =
        EditCommands(BackendCommand.PORTAL, PermissionNodes.ADMIN_PORTAL, messages, Message.PORTAL_CHANGE_SENT)
    private val names = { _: Any -> hub.managed().map { it.record.name } }
    private val portal = Argument(PORTAL, suggestions = names)
    private val portalOrLook = Argument(PORTAL, optional = true, suggestions = names)

    val subcommands: List<Subcommand> =
        listOf(
            edits.read("list") { list(it) },
            edits.read("info", portalOrLook) { call -> withPortal(call) { info(call, it) } },
            edits.change("wand", Argument(KIND, suggestions = { listOf(NETHER, END) })) { wand(it) },
            edits.change("create", Argument("name"), Argument("group"), EditCommands.strategyArgument) { create(it) },
            edits.change("edit", portalOrLook) { call ->
                withPortal(call) {
                    wands.edit(call.player, it)
                    giveWand(call.player)
                    call.sender.say(messages, Message.PORTAL_DRAWING_EDITS, PORTAL to it.record.name)
                }
            },
            edits.change("save") { save(it) },
            edits.change("cancel") { call ->
                val ended = wands.cancel(call.player)
                call.sender.say(messages, if (ended) Message.PORTAL_DRAWING_ENDED else Message.PORTAL_DRAWING_NONE)
            },
            edits.change("target", portal, Argument("group"), EditCommands.strategyArgument) { call ->
                withPortal(call) { withTarget(call) { target -> update(call, it) { setTarget(target) } } }
            },
            edits.change("rename", portal, Argument("name")) { call ->
                withPortal(call) { portal ->
                    val taken = hub.find(call.word("name"))?.takeUnless { it.record.portalId == portal.record.portalId }
                    withName(call, taken) { name -> update(call, portal) { setName(name) } }
                }
            },
            edits.change("teleport", portal) { call -> withPortal(call) { teleport(call, it) } },
            edits.change("delete", portalOrLook) { call ->
                withPortal(call) { send(call, PortalChangeRequest.newBuilder().setDeletePortalId(it.record.portalId)) }
            },
        )

    private fun list(call: Invocation) {
        val portals = hub.managed()
        if (portals.isEmpty()) return call.sender.say(messages, Message.PORTAL_LIST_EMPTY)
        call.sender.say(messages, Message.PORTAL_LIST_HEADER, "count" to portals.size)
        portals.forEach { (record, surface) ->
            call.sender.say(
                messages,
                Message.PORTAL_LIST_ENTRY,
                PORTAL to record.name,
                "group" to record.target.groupId,
                *location(surface),
            )
        }
    }

    private fun info(
        call: Invocation,
        portal: ManagedPortal,
    ) {
        val (record, surface) = portal
        val kind = if (surface.kind == PortalKind.END) Message.PORTAL_KIND_END else Message.PORTAL_KIND_NETHER
        val target = record.target
        call.sender.say(messages, Message.PORTAL_INFO_HEADER, PORTAL to record.name)
        call.sender.say(
            messages,
            Message.PORTAL_INFO_KIND,
            KIND to messages.text(kind),
            "blocks" to surface.blocks.size,
        )
        call.sender.say(messages, Message.PORTAL_INFO_LOCATION, *location(surface))
        call.sender.say(
            messages,
            Message.PORTAL_INFO_TARGET,
            "group" to target.groupId,
            EditCommands.STRATEGY to target.routingStrategy.typed(),
        )
    }

    private fun wand(call: Invocation) {
        val flat =
            when (call.word(KIND).lowercase(Locale.ROOT)) {
                NETHER -> false
                END -> true
                else -> return call.sender.say(messages, Message.PORTAL_KIND_INVALID)
            }
        val world =
            places.position(call.player)?.world
                ?: return call.sender.say(messages, Message.POSITION_UNKNOWN)
        wands.start(call.player, world, flat)
        giveWand(call.player)
        call.sender.say(messages, Message.PORTAL_DRAWING_STARTED)
    }

    /** What was painted becomes a portal of this server's group; the gateway gives it its id. */
    private fun create(call: Invocation) {
        wands.edited(call.player)?.let {
            return call.sender.say(messages, Message.PORTAL_DRAWING_OTHER, PORTAL to it.record.name)
        }
        withDrawing(call) { place ->
            withName(call, hub.find(call.word("name"))) { name ->
                withTarget(call) { target ->
                    val portal = Portal.newBuilder().setGroupId(groupId).setName(name)
                    val change = PortalChangeRequest.newBuilder().setCreate(portal.setPlace(place).setTarget(target))
                    if (send(call, change)) sent(call) { hub.find(name)?.record?.place == place }
                }
            }
        }
    }

    private fun save(call: Invocation) {
        val portal = wands.edited(call.player) ?: return call.sender.say(messages, Message.PORTAL_DRAWING_NONE)
        val id = portal.record.portalId
        withDrawing(call) { place ->
            if (update(call, portal) { setPlace(place) }) {
                sent(call) { hub.managed().any { it.record.portalId == id && it.record.place == place } }
            }
        }
    }

    private fun sent(
        call: Invocation,
        arrived: () -> Boolean,
    ) = wands.sent(call.player, arrived) { call.sender.say(messages, Message.PORTAL_DRAWING_KEPT) }

    /** In front of it, or beside one in the ground, facing it. */
    private fun teleport(
        call: Invocation,
        portal: ManagedPortal,
    ) {
        if (places.teleport(call.player, portal.surface.before(places.position(call.player)))) {
            call.sender.say(messages, Message.PORTAL_TELEPORTED, PORTAL to portal.record.name)
        } else {
            call.sender.say(messages, Message.WORLD_MISSING, "world" to portal.surface.world)
        }
    }

    private fun withPortal(
        call: Invocation,
        then: (ManagedPortal) -> Unit,
    ) {
        val name = call.optional(PORTAL)
        val found =
            if (name != null) {
                hub.find(name)
            } else {
                call.sender.player
                    ?.let(places::position)
                    ?.let { hub.lookedAt(it.eyes()) }
            }
        when {
            found != null -> then(found)
            name != null -> call.sender.say(messages, Message.PORTAL_NOT_FOUND, PORTAL to name)
            else -> call.sender.say(messages, Message.PORTAL_NOT_LOOKING)
        }
    }

    private fun withDrawing(
        call: Invocation,
        then: (PortalPlace) -> Unit,
    ) {
        val place = wands.place(call.player)
        when {
            place != null -> then(place)
            wands.draws(call.player) -> call.sender.say(messages, Message.PORTAL_DRAWING_EMPTY)
            else -> call.sender.say(messages, Message.PORTAL_DRAWING_NONE)
        }
    }

    // The API refuses without telling the player, so whatever it would refuse is checked here first.
    private fun withName(
        call: Invocation,
        taken: ManagedPortal?,
        then: (String) -> Unit,
    ) {
        val name = call.word("name")
        when {
            !PortalName.matches(name) -> call.sender.say(messages, Message.PORTAL_NAME_INVALID)
            taken != null -> call.sender.say(messages, Message.PORTAL_NAME_TAKEN, PORTAL to taken.record.name)
            else -> then(name)
        }
    }

    /** The group a portal shall lead to, which the gateway is asked for, so [then] runs a moment later. */
    private fun withTarget(
        call: Invocation,
        then: (PortalTarget) -> Unit,
    ) = edits.withStrategy(call) { strategy ->
        val group = call.word("group")
        queries.groups().whenComplete { groups, error ->
            val known = groups.orEmpty().any { it.groupId == group && it.groupType != GroupType.GROUP_TYPE_PROXY }
            when {
                error != null -> {
                    refuse(call, Message.ERROR_UNAVAILABLE)
                }

                !known -> {
                    refuse(call, Message.ERROR_UNKNOWN_GROUP)
                }

                else -> {
                    then(
                        PortalTarget
                            .newBuilder()
                            .setGroupId(group)
                            .setRoutingStrategy(strategy)
                            .build(),
                    )
                }
            }
        }
    }

    private fun refuse(
        call: Invocation,
        why: Message,
    ) = call.sender.say(messages, Message.FAILED, "error" to messages.text(why))

    /** Sends only what [edit] sets, so an edit made meanwhile elsewhere stays (D-0140). */
    private fun update(
        call: Invocation,
        portal: ManagedPortal,
        edit: PortalPatch.Builder.() -> PortalPatch.Builder,
    ): Boolean {
        val patch = PortalPatch.newBuilder().setPortalId(portal.record.portalId).edit()
        return send(call, PortalChangeRequest.newBuilder().setUpdate(patch))
    }

    private fun send(
        call: Invocation,
        change: PortalChangeRequest.Builder,
    ): Boolean = send(change.setActingPlayerUuid(call.player.toString())).also { edits.answer(call, it) }

    private fun location(surface: PortalSurface): Array<Pair<String, Any?>> =
        with(surface) { arrayOf("world" to world, "x" to corner.x, "y" to corner.y, "z" to corner.z) }

    private companion object {
        const val PORTAL = "portal"
        const val KIND = "kind"
        const val NETHER = "nether"
        const val END = "end"
    }
}
