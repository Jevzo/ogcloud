package io.ogwars.cloud.api.cases

import io.ogwars.cloud.api.auth.UserPermissions
import io.ogwars.cloud.api.punishments.ActingModerators
import io.ogwars.cloud.api.web.callerPermissions
import io.ogwars.cloud.contracts.PermissionNodes
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.audit.ActorType
import io.ogwars.cloud.domain.moderation.CaseHolder
import io.ogwars.cloud.domain.punishment.Moderator
import io.ogwars.cloud.domain.store.PermissionGroupStore
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.SessionStore
import io.ogwars.cloud.domain.store.UserPresence
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.domain.store.allOnline
import io.ogwars.cloud.domain.user.ApiPermission
import io.ogwars.cloud.domain.user.WebUser
import org.springframework.stereotype.Component
import java.util.UUID

/** Somebody who can be given a case. */
data class Assignee(
    val holder: CaseHolder,
    val around: Boolean,
)

/** Who may work on cases: dashboard users by their role, and players by the node of their rank (D-0363). */
@Component
class CaseWorkers(
    private val moderators: ActingModerators,
    private val users: WebUserStore,
    private val permissions: UserPermissions,
    private val presence: UserPresence,
    private val players: PlayerStore,
    private val sessions: SessionStore,
    private val ranks: PermissionGroupStore,
) {
    /** Whoever asks. Dashboards do so all the time, so it also notes that they are around, if somebody is [looking]. */
    fun caller(
        actor: Actor,
        looking: Boolean = true,
    ): CaseWorker {
        val holder = moderators.caller(actor).holder
        if (looking && actor.type == ActorType.USER && ApiPermission.MODERATION_WRITE.scope in callerPermissions()) {
            listOfNotNull(UUID.fromString(actor.id), holder.player).forEach(presence::seen)
        }
        return CaseWorker(holder, overrules = ApiPermission.MODERATION_CONFIGURE.scope in callerPermissions())
    }

    fun inGame(actor: Actor) = CaseWorker(moderators.inGame(actor).holder)

    /** An online player of that name who may work on cases; null for anybody else. */
    fun onlineByName(name: String): CaseHolder? {
        val player = players.findByName(name)?.takeIf { sessions.get(it.uuid) != null } ?: return null
        return if (moderators.handlesReports(player)) inGame(player.uuid, player.name) else null
    }

    /** Dashboard users, and whoever is online without being one of them. */
    fun assignees(): List<Assignee> {
        val granting =
            ranks
                .findAll()
                .map { it.value }
                .filter { it.grants(PermissionNodes.MOD_REPORTS) }
                .map { it.id }
        val online = sessions.allOnline().associateBy { it.playerUuid }
        val staff = allUsers().filter { it.enabled && ApiPermission.MODERATION_WRITE in permissions.of(it) }
        val linked = staff.mapNotNull { it.linkedPlayerUuid }.toSet()
        return staff.map { user ->
            val who = Moderator(Actor(ActorType.USER, user.id.toString()), user.username)
            Assignee(
                CaseHolder(who, user.linkedPlayerUuid),
                user.linkedPlayerUuid in online || presence.isAround(user.id),
            )
        } +
            online.values
                .filter { it.permissionGroupId in granting && it.playerUuid !in linked }
                .map { Assignee(inGame(it.playerUuid, it.playerName), around = true) }
    }

    private fun allUsers(): List<WebUser> =
        generateSequence(users.list(null, PAGE)) { page ->
            if (page.size < PAGE) null else users.list(page.last().value.id, PAGE)
        }.flatten().map { it.value }.toList()

    private fun inGame(
        uuid: UUID,
        name: String,
    ) = CaseHolder(Moderator(Actor(ActorType.PLAYER, uuid.toString()), name), uuid)

    private companion object {
        const val PAGE = 200
    }
}
