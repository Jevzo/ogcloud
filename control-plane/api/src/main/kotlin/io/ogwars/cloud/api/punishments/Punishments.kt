package io.ogwars.cloud.api.punishments

import io.ogwars.cloud.api.events.Announcements
import io.ogwars.cloud.api.events.Commands
import io.ogwars.cloud.api.events.TransferDestination
import io.ogwars.cloud.api.web.Cursors
import io.ogwars.cloud.api.web.Page
import io.ogwars.cloud.api.web.RefusedException
import io.ogwars.cloud.contracts.NodeErrors
import io.ogwars.cloud.contracts.TypedDurations
import io.ogwars.cloud.domain.common.IdGenerator
import io.ogwars.cloud.domain.player.Player
import io.ogwars.cloud.domain.punishment.Choice
import io.ogwars.cloud.domain.punishment.Punishment
import io.ogwars.cloud.domain.punishment.PunishmentFilter
import io.ogwars.cloud.domain.punishment.PunishmentKind
import io.ogwars.cloud.domain.punishment.PunishmentTemplate
import io.ogwars.cloud.domain.punishment.Sentence
import io.ogwars.cloud.domain.store.CaseStore
import io.ogwars.cloud.domain.store.PunishmentStore
import io.ogwars.cloud.domain.store.SessionStore
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Instant
import java.util.UUID

/** What a moderator orders: a template, which knows the reason and the length, or both of their own. */
sealed interface Order {
    data class ByTemplate(
        val template: PunishmentTemplate,
    ) : Order

    data class Custom(
        val sentence: Sentence,
    ) : Order
}

/**
 * Mutes, kicks and bans (D-0364). What the dashboard orders and what comes from the game is decided here alike: whether
 * the moderator may, whether the player is protected, and which step of a template it is.
 */
@Service
class Punishments(
    private val punishments: PunishmentStore,
    private val cases: CaseStore,
    private val sessions: SessionStore,
    private val moderators: ActingModerators,
    private val announcements: Announcements,
    private val commands: Commands,
    private val transactions: TransactionTemplate,
    private val ids: IdGenerator,
    private val clock: Clock,
) {
    fun list(
        filter: PunishmentFilter,
        before: UUID?,
        limit: Int,
    ): Page<Punishment> = Cursors.page(punishments.list(filter, clock.instant(), before, limit + 1), limit) { it.id }

    fun get(id: UUID): Punishment =
        punishments.find(id) ?: throw NoSuchElementException("Punishment $id does not exist")

    /** What those of the templates [among] that the moderator may use would give the player. */
    fun choices(
        moderator: ActingModerator,
        player: Player,
        among: List<PunishmentTemplate>,
    ): List<Choice> {
        val now = clock.instant()
        val earlier = punishments.list(PunishmentFilter(player.uuid), now, before = null, limit = Int.MAX_VALUE)
        return among.filter { it.kind.right in moderator.rights }.map { it.next(earlier, now) }
    }

    /**
     * An order of the same [id] that comes again punishes nobody twice. It is for [case], which is asked in the
     * transaction that punishes: by default the one the moderator has about the player.
     */
    fun punish(
        moderator: ActingModerator,
        player: Player,
        order: Order,
        id: UUID = ids.next(),
        case: () -> UUID? = { cases.openAbout(player.uuid)?.takeIf { it.isHeldBy(moderator.holder) }?.id },
    ): Punishment {
        val kind = checked(moderator, player, order)
        if (kind == PunishmentKind.KICK) return kick(moderator, player, order, id, case)
        val added = transactions.execute { add(moderator, player, order, id, case()) }
        announcements.playerProfiles(moderator.who.actor, listOf(player.uuid))
        return checkNotNull(added)
    }

    /** Stands in the history only if the proxies hear of it. */
    private fun kick(
        moderator: ActingModerator,
        player: Player,
        order: Order,
        id: UUID,
        case: () -> UUID?,
    ): Punishment {
        // Delivered again: whoever was kicked is offline, or back and kicked only once.
        punishments.find(id)?.let { return it }
        if (sessions.get(player.uuid) == null) {
            throw refused(HttpStatus.CONFLICT, NodeErrors.PLAYER_OFFLINE, "${player.name} is not online")
        }
        val kicked =
            transactions.execute {
                add(moderator, player, order, id, case()).also {
                    commands.transferPlayer(moderator.who.actor, player.uuid, TransferDestination.Punished(it))
                }
            }
        return checkNotNull(kicked)
    }

    private fun add(
        moderator: ActingModerator,
        player: Player,
        order: Order,
        id: UUID,
        case: UUID?,
    ): Punishment {
        val now = clock.instant()
        return when (order) {
            is Order.ByTemplate -> {
                punishments.add(id, player.uuid, moderator.who, now, order.template.id, case) { earlier ->
                    val next = order.template.next(earlier, now)
                    // Two moderators saw the same offence, which must not cost the player the next step.
                    if (next.running) {
                        val message = "'${order.template.name}' still runs for ${player.name}"
                        throw refused(HttpStatus.CONFLICT, NodeErrors.ALREADY_PUNISHED, message)
                    }
                    next.sentence
                }
            }

            is Order.Custom -> {
                punishments.add(id, player.uuid, moderator.who, now, null, case) { order.sentence }
            }
        }
    }

    /** Refuses what the moderator may not do to this player; returns what kind it is. */
    private fun checked(
        moderator: ActingModerator,
        player: Player,
        order: Order,
    ): PunishmentKind {
        val kind =
            when (order) {
                is Order.ByTemplate -> {
                    order.template.kind
                }

                is Order.Custom -> {
                    moderator.require(PunishmentRight.CUSTOM)
                    order.sentence.requireValid()
                    order.sentence.duration?.let(TypedDurations::requireSensible)
                    order.sentence.kind
                }
            }
        moderator.require(kind.right)
        if (moderators.isProtected(player) && PunishmentRight.OVERRIDE !in moderator.rights) {
            throw refused(
                HttpStatus.FORBIDDEN,
                NodeErrors.PLAYER_PROTECTED,
                "${player.name} is protected: this needs ${PunishmentRight.OVERRIDE.permission.scope}",
            )
        }
        return kind
    }

    /** Ends every mute, or every ban, that ran for the player when it was ordered. An erased player may have one too (D-0365). */
    fun lift(
        moderator: ActingModerator,
        playerUuid: UUID,
        kind: PunishmentKind,
        ordered: Instant = clock.instant(),
    ) {
        moderator.requireMayEnd(playerUuid)
        require(kind != PunishmentKind.KICK) { "A kick cannot be lifted" }
        if (punishments.lift(playerUuid, kind, moderator.who, ordered) == 0) {
            val message = "The player has no ${kind.name.lowercase()} that runs"
            throw refused(HttpStatus.CONFLICT, NodeErrors.NOTHING_TO_LIFT, message)
        }
        announcements.playerProfiles(moderator.who.actor, listOf(playerUuid))
    }

    fun shorten(
        moderator: ActingModerator,
        id: UUID,
        endsAt: Instant,
    ): Punishment {
        moderator.requireMayEnd(get(id).playerUuid)
        val now = clock.instant()
        require(endsAt.isAfter(now)) { "endsAt has passed; lift the punishment instead" }
        return punishments.shorten(id, endsAt, now).also {
            announcements.playerProfiles(moderator.who.actor, listOf(it.playerUuid))
        }
    }

    /** Nobody ends or shortens their own punishment, but whoever may punish anyone (D-0368). */
    private fun ActingModerator.requireMayEnd(punished: UUID) {
        require(PunishmentRight.LIFT)
        if (punished == player && PunishmentRight.OVERRIDE !in rights) {
            throw refused(HttpStatus.FORBIDDEN, NodeErrors.OWN_PUNISHMENT, "Nobody ends their own punishment")
        }
    }

    private fun ActingModerator.require(right: PunishmentRight) {
        if (right in rights) return
        throw refused(HttpStatus.FORBIDDEN, NodeErrors.NOT_PERMITTED, "Requires ${right.permission.scope}")
    }

    private fun refused(
        status: HttpStatus,
        reason: String,
        message: String,
    ) = RefusedException(status, reason, message)
}
