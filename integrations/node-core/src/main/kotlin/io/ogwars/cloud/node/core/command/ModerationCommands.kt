package io.ogwars.cloud.node.core.command

import io.ogwars.cloud.contracts.PermissionNodes
import io.ogwars.cloud.contracts.TypedDurations
import io.ogwars.cloud.contracts.events.v1.AdminOutcome
import io.ogwars.cloud.contracts.events.v1.Punishment
import io.ogwars.cloud.contracts.events.v1.PunishmentKind
import io.ogwars.cloud.contracts.node.v1.AdminRequest
import io.ogwars.cloud.contracts.node.v1.CustomPunishment
import io.ogwars.cloud.contracts.node.v1.PlayerNote
import io.ogwars.cloud.contracts.node.v1.PunishmentLift
import io.ogwars.cloud.contracts.node.v1.PunishmentOrder
import io.ogwars.cloud.contracts.node.v1.PunishmentTemplate
import io.ogwars.cloud.contracts.node.v1.SecondAccount
import io.ogwars.cloud.contracts.toInstant
import io.ogwars.cloud.contracts.toJavaDuration
import io.ogwars.cloud.contracts.toProtoDuration
import io.ogwars.cloud.node.client.NodeSession
import io.ogwars.cloud.node.core.moderation.PunishmentTexts
import io.ogwars.cloud.node.core.moderation.runsAt
import io.ogwars.cloud.node.core.query.NodeQueries
import io.ogwars.cloud.node.core.runtime.OnlinePlayer
import io.ogwars.cloud.node.core.text.ChatAction
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.text.reason
import io.ogwars.cloud.text.RichText
import java.time.Clock
import java.util.UUID

/**
 * `/ogcloud punish`, `lift` and `history` (D-0364). The gateway checks the moderator and the API decides, whose answer
 * comes back as an [AdminOutcome].
 */
internal class ModerationCommands(
    messages: Messages,
    private val punishments: PunishmentTexts,
    private val queries: NodeQueries,
    private val cases: CaseCommands,
    session: NodeSession,
    onlinePlayers: (UUID?) -> List<OnlinePlayer>,
    private val clock: Clock,
) : GatewayCommands(messages, session) {
    private val player = Argument("player", suggestions = { sender -> onlinePlayers(sender.player).map { it.name } })

    /** The templates as last read, for tab completion alone. */
    @Volatile
    private var completed: List<PunishmentTemplate> = emptyList()

    val subcommands =
        listOf(
            Subcommand(
                listOf(PUNISH),
                listOf(player, Argument("punishment", Argument.Kind.REST, optional = true, suggestions = ::choices)),
                PUNISHING.first(),
                playersOnly = true,
                otherPermissions = PUNISHING.drop(1),
            ) { punish(it) },
            Subcommand(
                listOf("lift"),
                listOf(player, Argument("mute|ban", suggestions = { LASTING.map { it.typed } })),
                PermissionNodes.MOD_LIFT,
                playersOnly = true,
            ) { lift(it) },
            Subcommand(listOf("history"), listOf(player), PermissionNodes.MOD_HISTORY) { history(it) },
        )

    /** Reads the templates again, since nobody announces their changes to the proxies. */
    fun refreshTemplates() {
        queries.punishmentTemplates().whenComplete { templates, error ->
            // Completion goes on with what it had, and the commands themselves ask anew.
            if (error == null) completed = templates
        }
    }

    /** What the moderator reads who asked for it. */
    fun answer(outcome: AdminOutcome): RichText {
        val name = outcome.subjectName
        return when (outcome.outcomeCase) {
            AdminOutcome.OutcomeCase.PUNISHED -> {
                punished(name, outcome.punished)
            }

            AdminOutcome.OutcomeCase.LIFTED -> {
                val banned = outcome.lifted == PunishmentKind.PUNISHMENT_KIND_BAN
                messages.prefixed(if (banned) Message.LIFTED_BAN else Message.LIFTED_MUTE, "player" to name)
            }

            else -> {
                messages.prefixed(Message.FAILED, "error" to messages.reason(outcome.refused))
            }
        }
    }

    private fun punished(
        name: String,
        punishment: Punishment,
    ): RichText {
        val said = listOf("player" to name, "reason" to punishment.reason, "id" to punishment.number)
        val length = "length" to punishments.length(punishment)
        return when (Kind.of(punishment.kind)) {
            Kind.MUTE -> messages.prefixed(Message.PUNISHED_MUTE, *(said + length).toTypedArray())
            Kind.BAN -> messages.prefixed(Message.PUNISHED_BAN, *(said + length).toTypedArray())
            Kind.KICK, null -> messages.prefixed(Message.PUNISHED_KICK, *said.toTypedArray())
        }
    }

    private fun punish(call: Invocation) =
        answer(call, queries.punishmentTemplates()) { templates ->
            completed = templates
            val typed = call.optional("punishment") ?: return@answer list(call, templates)
            val order = PunishmentOrder.newBuilder().setPlayerName(call.word("player"))
            val template = templates.firstOrNull { it.name.equals(typed, ignoreCase = true) }
            if (template != null) {
                order.setTemplateName(template.name)
            } else {
                order.setCustom(custom(call, typed) ?: return@answer)
            }
            admin(call, AdminRequest.newBuilder().setPunish(order)) {
                reply(call, Message.PUNISH_SENT, "player" to call.word("player"))
            }
        }

    /** `mute|ban <length> <reason>` or `kick <reason>`; null once the moderator was told what is wrong with it. */
    private fun custom(
        call: Invocation,
        typed: String,
    ): CustomPunishment? {
        val words = typed.split(' ').filter(String::isNotEmpty)
        val kind = Kind.of(words.first())
        if (kind == null) {
            reply(call, Message.PUNISHMENT_UNKNOWN, "punishment" to typed, "player" to call.word("player"))
            return null
        }
        val said = if (kind.lasts) words.drop(2) else words.drop(1)
        if (said.isEmpty()) {
            reply(call, Message.USAGE, "usage" to "$PUNISH ${call.word("player")} ${kind.usage}")
            return null
        }
        val custom = CustomPunishment.newBuilder().setKind(kind.proto).setReason(said.joinToString(" "))
        if (kind.lasts) {
            val length =
                runCatching { TypedDurations.parse(words[1]) }.getOrElse {
                    reply(call, Message.DURATION_INVALID, "duration" to words[1])
                    return null
                }
            length?.let { custom.setDuration(it.toProtoDuration()) }
        }
        return custom.build()
    }

    /** The templates the moderator may use, each to click. */
    private fun list(
        call: Invocation,
        templates: List<PunishmentTemplate>,
    ) {
        val target = call.word("player")
        val usable = templates.filter { mayUse(call.sender, it) }.sortedBy { it.name.lowercase() }
        if (usable.isEmpty()) {
            reply(call, Message.PUNISH_LIST_EMPTY)
        } else {
            reply(call, Message.PUNISH_LIST_HEADER, "player" to target)
        }
        // A click only fills in the command, since nobody should be banned by one.
        usable.forEach { call.sender.offer(ChatAction(entry(it), "/ogcloud $PUNISH $target ${it.name}", runs = false)) }
        Kind.entries.filter { mayMakeUp(call.sender, it) }.forEach {
            val line = messages.prefixed(Message.PUNISH_LIST_OWN, "usage" to it.usage)
            call.sender.offer(ChatAction(line, "/ogcloud $PUNISH $target ${it.typed} ", runs = false))
        }
    }

    private fun entry(template: PunishmentTemplate): RichText {
        val name = "punishment" to template.name
        val kind = "kind" to Kind.of(template.kind)?.let { messages.text(it.text) }
        val lengths =
            template.stepsList.map {
                punishments.length(if (it.hasDuration()) it.duration.toJavaDuration() else null)
            }
        val all = lengths.reduceOrNull { said, next -> said + RichText.plain(", ") + next }
        return if (all == null) {
            messages.prefixed(Message.PUNISH_LIST_KICK, name, kind)
        } else {
            messages.prefixed(Message.PUNISH_LIST_ENTRY, name, kind, "lengths" to all)
        }
    }

    private fun lift(call: Invocation) {
        val kind = Kind.of(call.word("mute|ban"))?.takeIf { it.lasts }
        if (kind == null) {
            reply(call, Message.USAGE, "usage" to "lift ${call.word("player")} mute|ban")
            return
        }
        val lift = PunishmentLift.newBuilder().setPlayerName(call.word("player")).setKind(kind.proto)
        admin(call, AdminRequest.newBuilder().setLift(lift)) {
            reply(call, Message.LIFT_SENT, "player" to call.word("player"))
        }
    }

    private fun history(call: Invocation) =
        answer(call, queries.punishments(call.word("player"), call.player)) { found ->
            when {
                found == null -> {
                    reply(call, Message.PLAYER_UNKNOWN, "player" to call.word("player"))
                }

                else -> {
                    val any = if (found.punishmentsCount == 0) Message.HISTORY_EMPTY else Message.HISTORY_HEADER
                    reply(call, any, "player" to found.playerName)
                    found.punishmentsList.forEach { call.sender.reply(line(it)) }
                    if (found.casesCount > 0) reply(call, Message.HISTORY_CASES)
                    found.casesList.forEach {
                        call.sender.reply(cases.history(it, punishments.date(it.openedAt.toInstant())))
                    }
                    if (found.secondAccountsCount > 0) reply(call, Message.HISTORY_ACCOUNTS)
                    found.secondAccountsList.forEach { call.sender.reply(line(it)) }
                    if (found.notesCount > 0) reply(call, Message.HISTORY_NOTES)
                    found.notesList.forEach { call.sender.reply(line(it)) }
                }
            }
        }

    private fun line(account: SecondAccount): RichText {
        val player = "player" to account.playerName
        if (!account.hasBan()) {
            val joined = "date" to punishments.date(account.joinedAt.toInstant())
            return messages.prefixed(Message.HISTORY_ACCOUNT, player, joined)
        }
        return messages.prefixed(
            Message.HISTORY_ACCOUNT_BANNED,
            player,
            "length" to punishments.length(account.ban),
            "reason" to account.ban.reason,
        )
    }

    private fun line(note: PlayerNote): RichText =
        messages.prefixed(
            Message.HISTORY_NOTE,
            "date" to punishments.date(note.writtenAt.toInstant()),
            "text" to note.text.replace('\n', ' '),
            "moderator" to punishments.moderator(note.moderator),
        )

    private fun line(punishment: Punishment): RichText {
        val kind = Kind.of(punishment.kind)
        val said =
            listOf(
                "id" to punishment.number,
                "date" to punishments.date(punishment.issuedAt.toInstant()),
                "kind" to kind?.let { messages.text(it.text) },
                "reason" to punishment.reason,
                "moderator" to punishments.moderator(punishment.moderator),
            )
        if (kind?.lasts != true) return messages.prefixed(Message.HISTORY_KICK, *said.toTypedArray())
        val state =
            when {
                punishment.hasLiftedAt() -> Message.HISTORY_LIFTED
                punishment.runsAt(clock.instant()) -> Message.HISTORY_RUNS
                else -> Message.HISTORY_OVER
            }
        val length = "length" to punishments.length(punishment)
        return messages.prefixed(
            Message.HISTORY_ENTRY,
            *(said + length + ("state" to messages.text(state))).toTypedArray(),
        )
    }

    private fun choices(sender: CommandSender): List<String> =
        completed.filter { mayUse(sender, it) }.map { it.name } +
            Kind.entries.filter { mayMakeUp(sender, it) }.map { it.typed }

    private fun mayUse(
        sender: CommandSender,
        template: PunishmentTemplate,
    ) = Kind.of(template.kind)?.let { sender.hasPermission(it.node) } ?: false

    private fun mayMakeUp(
        sender: CommandSender,
        kind: Kind,
    ) = sender.hasPermission(PermissionNodes.MOD_CUSTOM) && sender.hasPermission(kind.node)

    private enum class Kind(
        val proto: PunishmentKind,
        val node: String,
        val text: Message,
        val lasts: Boolean = true,
    ) {
        MUTE(PunishmentKind.PUNISHMENT_KIND_MUTE, PermissionNodes.MOD_MUTE, Message.PUNISHMENT_KIND_MUTE),
        KICK(
            PunishmentKind.PUNISHMENT_KIND_KICK,
            PermissionNodes.MOD_KICK,
            Message.PUNISHMENT_KIND_KICK,
            lasts = false,
        ),
        BAN(PunishmentKind.PUNISHMENT_KIND_BAN, PermissionNodes.MOD_BAN, Message.PUNISHMENT_KIND_BAN),
        ;

        /** As moderators type it. */
        val typed = name.lowercase()
        val usage = if (lasts) "$typed <length> <reason>" else "$typed <reason>"

        companion object {
            fun of(kind: PunishmentKind): Kind? = entries.firstOrNull { it.proto == kind }

            fun of(typed: String): Kind? = entries.firstOrNull { it.typed.equals(typed, ignoreCase = true) }
        }
    }

    companion object {
        const val PUNISH = "punish"

        /** Any of them is enough for the command itself; the gateway asks for the one the punishment needs. */
        val PUNISHING = listOf(PermissionNodes.MOD_MUTE, PermissionNodes.MOD_KICK, PermissionNodes.MOD_BAN)
        private val LASTING = Kind.entries.filter { it.lasts }
    }
}
