package io.ogwars.cloud.api.punishments

import io.ogwars.cloud.api.auth.clients.OAuthClientManagement
import io.ogwars.cloud.api.web.callerPermissions
import io.ogwars.cloud.contracts.PermissionNodes
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.audit.ActorType
import io.ogwars.cloud.domain.moderation.CaseHolder
import io.ogwars.cloud.domain.permission.PermissionGroup
import io.ogwars.cloud.domain.player.Player
import io.ogwars.cloud.domain.punishment.Moderator
import io.ogwars.cloud.domain.punishment.PunishmentKind
import io.ogwars.cloud.domain.store.PermissionGroupStore
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.domain.user.ApiPermission
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Component
import java.time.Clock
import java.util.UUID

/** What a moderator may do, by a permission of the dashboard or one of the game (D-0364). */
enum class PunishmentRight(
    val permission: ApiPermission,
    val node: String,
) {
    MUTE(ApiPermission.PUNISHMENTS_MUTE, PermissionNodes.MOD_MUTE),
    KICK(ApiPermission.PUNISHMENTS_KICK, PermissionNodes.MOD_KICK),
    BAN(ApiPermission.PUNISHMENTS_BAN, PermissionNodes.MOD_BAN),

    /** A reason and a length of one's own. */
    CUSTOM(ApiPermission.PUNISHMENTS_CUSTOM, PermissionNodes.MOD_CUSTOM),
    LIFT(ApiPermission.PUNISHMENTS_LIFT, PermissionNodes.MOD_LIFT),

    /** Also those who are protected from it. */
    OVERRIDE(ApiPermission.PUNISHMENTS_OVERRIDE, PermissionNodes.MOD_OVERRIDE),
}

val PunishmentKind.right: PunishmentRight
    get() =
        when (this) {
            PunishmentKind.MUTE -> PunishmentRight.MUTE
            PunishmentKind.KICK -> PunishmentRight.KICK
            PunishmentKind.BAN -> PunishmentRight.BAN
        }

data class ActingModerator(
    val who: Moderator,
    val rights: Set<PunishmentRight>,
    /** The account they play with, if one is linked. */
    val player: UUID? = null,
) {
    /** As cases know them (D-0363). */
    val holder: CaseHolder get() = CaseHolder(who, player)

    companion object {
        /** Nobody in person, such as the chat filter: may punish everybody but the protected. */
        fun automatic(
            actor: Actor,
            name: String,
        ) = ActingModerator(Moderator(actor, name), PunishmentRight.entries.toSet() - PunishmentRight.OVERRIDE)
    }
}

/** Who punishes, under the name others know them by, and what they may. */
@Component
class ActingModerators(
    private val users: WebUserStore,
    private val clients: OAuthClientManagement,
    private val players: PlayerStore,
    private val groups: PermissionGroupStore,
    private val clock: Clock,
) {
    /** Somebody at the dashboard, or a script, with the rights of their access token. */
    fun caller(actor: Actor): ActingModerator {
        val granted = callerPermissions()
        val rights = PunishmentRight.entries.filter { it.permission.scope in granted }
        val (name, player) = accountOf(actor)
        return ActingModerator(Moderator(actor, name), rights.toSet(), player)
    }

    /** A player with the rights of their rank. */
    fun inGame(actor: Actor): ActingModerator {
        val player = players.find(UUID.fromString(actor.id))
        val rank = player?.let(::rankOf)
        val rights = PunishmentRight.entries.filter { rank?.grants(it.node) == true }
        return ActingModerator(Moderator(actor, player?.name), rights.toSet(), player?.uuid)
    }

    /** Whether the player may work on cases in game. */
    fun handlesReports(player: Player): Boolean = isAllowed(player, PermissionNodes.MOD_REPORTS)

    /** Whom only holders of [PunishmentRight.OVERRIDE] may punish. */
    fun isProtected(player: Player): Boolean = isAllowed(player, PermissionNodes.MOD_PROTECTED)

    /** Whether the player's rank holds [node]. */
    fun isAllowed(
        player: Player,
        node: String,
    ): Boolean = rankOf(player).grants(node)

    /** As a login resolves it: a rank that ended no longer counts, even before the controller took it away. */
    private fun rankOf(player: Player): PermissionGroup {
        val held = player.rank.takeUnless { it.isExpired(clock.instant()) }?.let { groups.find(it.groupId) }
        return (held ?: groups.findDefault()).value
    }

    /** What others call them, and whom they play with. */
    private fun accountOf(actor: Actor): Pair<String?, UUID?> =
        when (actor.type) {
            // An erased user's token stays good for minutes, but nothing may name them again (D-0049).
            ActorType.USER -> {
                val user = users.find(UUID.fromString(actor.id))?.value
                user?.let { it.username to it.linkedPlayerUuid }
                    ?: throw AccessDeniedException("This account no longer exists")
            }

            ActorType.CLIENT -> {
                clients.get(actor.id).name to null
            }

            ActorType.PLAYER, ActorType.SYSTEM -> {
                null to null
            }
        }
}
