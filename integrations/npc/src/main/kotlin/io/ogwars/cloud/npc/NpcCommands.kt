package io.ogwars.cloud.npc

import io.ogwars.cloud.contracts.PermissionNodes
import io.ogwars.cloud.contracts.node.v1.NpcAction
import io.ogwars.cloud.contracts.node.v1.NpcChangeRequest
import io.ogwars.cloud.contracts.node.v1.NpcPatch
import io.ogwars.cloud.contracts.node.v1.NpcTransfer
import io.ogwars.cloud.node.core.command.Argument
import io.ogwars.cloud.node.core.command.BackendCommand
import io.ogwars.cloud.node.core.command.EditCommands
import io.ogwars.cloud.node.core.command.Invocation
import io.ogwars.cloud.node.core.command.Subcommand
import io.ogwars.cloud.node.core.command.say
import io.ogwars.cloud.node.core.command.typed
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.text.StoredTexts
import io.ogwars.cloud.node.core.world.PlayerPlaces
import io.ogwars.cloud.node.core.world.toPosition
import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.text.TextField
import io.ogwars.cloud.text.describe
import java.util.Locale
import java.util.UUID
import io.ogwars.cloud.contracts.node.v1.Npc as ManagedNpc

/**
 * `/ogcloud npc ...` on a backend (D-0129, v1's NPC command): changes go to the API through the gateway with the
 * player as actor, as patches of what they change (D-0140). NPCs are named by their id or a unique end of it.
 */
class NpcCommands(
    private val hub: NpcHub<*>,
    private val messages: Messages,
    private val texts: StoredTexts,
    private val groupId: String,
    private val places: PlayerPlaces,
    private val send: (NpcChangeRequest.Builder) -> Boolean,
) {
    private val npc = Argument("npc", suggestions = { hub.managed().map { short(it.npcId) } })

    private val edits = EditCommands(BackendCommand.NPC, PermissionNodes.ADMIN_NPC, messages, Message.NPC_CHANGE_SENT)

    val subcommands: List<Subcommand> =
        listOf(
            edits.read("list") { list(it) },
            edits.read("info", Argument("npc", optional = true, suggestions = npc.suggestions)) { info(it) },
            edits.change("create", Argument("title", Argument.Kind.REST, optional = true)) { create(it) },
            edits.change("delete", npc) { call ->
                withNpc(call) { send(call, NpcChangeRequest.newBuilder().setDeleteNpcId(it.npcId)) }
            },
            edits.change("movehere", npc) { call ->
                val here = places.position(call.player) ?: return@change positionUnknown(call)
                update(call) { setLocation(here.toProto()) }
            },
            edits.change("teleport", npc) { call ->
                withNpc(call) { target ->
                    if (places.teleport(call.player, target.location.toPosition())) {
                        call.sender.say(messages, Message.NPC_TELEPORTED, "npc" to short(target.npcId))
                    } else {
                        call.sender.say(messages, Message.WORLD_MISSING, "world" to target.location.world)
                    }
                }
            },
            edits.change("title", npc, Argument("text", Argument.Kind.REST)) { call ->
                checked(call, TextField.NPC_TITLE, text(call)) { update(call) { setTitle(it) } }
            },
            edits.change("subtitle", npc, Argument("text", Argument.Kind.REST)) { call ->
                checked(call, TextField.NPC_SUBTITLE, text(call)) { update(call) { setSubtitle(it) } }
            },
            edits.change("skin", npc, Argument("clear")) { call ->
                if (!call.word("clear").equals(CLEAR, ignoreCase = true)) return@change usage(call, "skin <npc> $CLEAR")
                update(call) { setSkinTexture("").setSkinSignature("") }
            },
            edits.change("lookat", npc, Argument("enabled", Argument.Kind.BOOLEAN)) { call ->
                update(call) { setLookAtPlayers(call.bool("enabled")) }
            },
            action("leftaction") { action -> setLeftClick(action) },
            action("rightaction") { action -> setRightClick(action) },
        )

    /** `leftaction|rightaction <npc> none` or `... transfer <group> [strategy]`. */
    private fun action(
        name: String,
        set: NpcPatch.Builder.(NpcAction) -> NpcPatch.Builder,
    ) = edits.change(
        name,
        npc,
        Argument("action", suggestions = { listOf(NONE, TRANSFER) }),
        Argument("group", optional = true),
        EditCommands.strategyArgument,
    ) { call ->
        val action = call.word("action").lowercase(Locale.ROOT)
        val group = call.optional("group")
        when {
            action == NONE -> {
                update(call) { set(NpcAction.getDefaultInstance()) }
            }

            action == TRANSFER && group != null -> {
                edits.withStrategy(call) { strategy ->
                    val transfer = NpcTransfer.newBuilder().setGroupId(group).setRoutingStrategy(strategy)
                    update(call) { set(NpcAction.newBuilder().setTransfer(transfer).build()) }
                }
            }

            else -> {
                call.sender.say(messages, Message.NPC_ACTION_INVALID)
            }
        }
    }

    private fun list(call: Invocation) {
        val npcs = hub.managed()
        if (npcs.isEmpty()) return call.sender.say(messages, Message.NPC_LIST_EMPTY)
        call.sender.say(messages, Message.NPC_LIST_HEADER, "count" to npcs.size)
        npcs.forEach {
            call.sender.say(
                messages,
                Message.NPC_LIST_ENTRY,
                "npc" to short(it.npcId),
                "title" to texts.parse(it.title),
                "world" to it.location.world,
                "x" to round(it.location.x),
                "y" to round(it.location.y),
                "z" to round(it.location.z),
            )
        }
    }

    private fun info(call: Invocation) {
        val target =
            call.optional("npc")?.let { reference ->
                hub.findManaged(reference)
                    ?: return call.sender.say(messages, Message.NPC_NOT_FOUND, "npc" to reference)
            } ?: call.sender.player
                ?.let(places::position)
                ?.let(hub::lookedAt)
                ?: return call.sender.say(messages, Message.NPC_NOT_LOOKING)
        val say = { message: Message, values: Array<Pair<String, Any?>> -> call.sender.say(messages, message, *values) }
        say(Message.NPC_INFO_HEADER, arrayOf("npc" to target.npcId))
        say(Message.NPC_INFO_TITLE, arrayOf("title" to texts.parse(target.title)))
        say(Message.NPC_INFO_SUBTITLE, arrayOf("subtitle" to texts.parse(target.subtitle)))
        val at = target.location
        say(
            Message.NPC_INFO_LOCATION,
            arrayOf(
                "world" to at.world,
                "x" to round(at.x),
                "y" to round(at.y),
                "z" to round(at.z),
            ),
        )
        val skin = if (target.skinTexture.isEmpty()) Message.NPC_SKIN_DEFAULT else Message.NPC_SKIN_CUSTOM
        say(Message.NPC_INFO_SKIN, arrayOf("skin" to messages.text(skin)))
        say(
            Message.NPC_INFO_LOOK,
            arrayOf("look" to messages.text(if (target.lookAtPlayers) Message.YES else Message.NO)),
        )
        say(Message.NPC_INFO_LEFT, arrayOf("action" to describe(target.leftClick)))
        say(Message.NPC_INFO_RIGHT, arrayOf("action" to describe(target.rightClick)))
    }

    /** A new NPC of this server's group where the player stands; the gateway gives it its id (D-0129). */
    private fun create(call: Invocation) =
        checked(call, TextField.NPC_TITLE, call.optional("title").orEmpty()) { title ->
            val here = places.position(call.player) ?: return@checked positionUnknown(call)
            val npc =
                ManagedNpc
                    .newBuilder()
                    .setGroupId(groupId)
                    .setLocation(here.toProto())
                    .setTitle(title)
                    .setLookAtPlayers(true)
            send(call, NpcChangeRequest.newBuilder().setCreate(npc))
        }

    /** The API refuses an invalid text without telling the player, so it is checked here first (D-0205). */
    private fun checked(
        call: Invocation,
        field: TextField,
        text: String,
        then: (String) -> Unit,
    ) {
        val errors = field.validate(text)
        if (errors.isEmpty()) {
            then(text)
        } else {
            call.sender.say(
                messages,
                Message.NPC_TEXT_INVALID,
                "errors" to errors.describe(),
            )
        }
    }

    /** Sends only the fields [edit] sets, so edits made meanwhile elsewhere stay (D-0140). */
    private fun update(
        call: Invocation,
        edit: NpcPatch.Builder.() -> NpcPatch.Builder,
    ) = withNpc(call) {
        send(call, NpcChangeRequest.newBuilder().setUpdate(NpcPatch.newBuilder().setNpcId(it.npcId).edit()))
    }

    private fun positionUnknown(call: Invocation) = call.sender.say(messages, Message.POSITION_UNKNOWN)

    private fun withNpc(
        call: Invocation,
        then: (ManagedNpc) -> Unit,
    ) {
        val reference = call.word("npc")
        val target =
            hub.findManaged(reference) ?: return call.sender.say(messages, Message.NPC_NOT_FOUND, "npc" to reference)
        then(target)
    }

    private fun send(
        call: Invocation,
        change: NpcChangeRequest.Builder,
    ) = edits.answer(call, send(change.setActingPlayerUuid(call.player.toString())))

    private fun usage(
        call: Invocation,
        usage: String,
    ) = call.sender.say(messages, Message.USAGE, "usage" to "${BackendCommand.NPC.word} $usage")

    /** `off` clears a line, as in v1. */
    private fun text(call: Invocation): String =
        call.word("text").takeUnless { it.equals(OFF, ignoreCase = true) }.orEmpty()

    private fun describe(action: NpcAction): RichText =
        if (!action.hasTransfer()) {
            messages.text(Message.NONE)
        } else {
            val (group, strategy) = action.transfer.let { it.groupId to it.routingStrategy.typed() }
            messages.text(Message.NPC_ACTION_TRANSFER, "group" to group, "strategy" to strategy)
        }

    /** The id's random tail, as UUIDv7s made in the same minute share their start. */
    private fun short(id: String) = id.takeLast(SHORT_ID)

    private fun round(value: Double) = "%.1f".format(Locale.ROOT, value)

    private companion object {
        const val SHORT_ID = 8
        const val CLEAR = "clear"
        const val OFF = "off"
        const val NONE = "none"
        const val TRANSFER = "transfer"
    }
}
