package io.ogwars.cloud.api.cases

import io.ogwars.cloud.api.events.Announcements
import io.ogwars.cloud.api.events.Commands
import io.ogwars.cloud.api.events.TransferDestination
import io.ogwars.cloud.api.punishments.ActingModerators
import io.ogwars.cloud.api.web.RefusedException
import io.ogwars.cloud.contracts.NodeErrors
import io.ogwars.cloud.contracts.PermissionNodes
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.SessionStore
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import java.time.Clock
import java.util.UUID

/** Hides moderators from everybody but the team, and takes them beside the player a case is about (D-0363). */
@Component
class CaseJoins(
    private val cases: Cases,
    private val moderators: ActingModerators,
    private val players: PlayerStore,
    private val sessions: SessionStore,
    private val commands: Commands,
    private val announcements: Announcements,
    private val clock: Clock,
) {
    /** The worker's own player goes, whichever way they ask; taking the case is not needed for a look. */
    fun join(
        worker: CaseWorker,
        id: UUID,
    ) {
        val case = cases.unfinished(worker.holder, id)
        val moderator =
            worker.holder.player?.let(players::find)
                ?: throw refused(NodeErrors.NOT_MODERATOR, "Link your Minecraft account to join players")
        if (!moderators.isAllowed(moderator, PermissionNodes.MOD_VANISH)) {
            val message = "The rank of ${moderator.name} lacks ${PermissionNodes.MOD_VANISH}"
            throw refused(NodeErrors.NOT_PERMITTED, message)
        }
        if (sessions.get(moderator.uuid) == null) {
            throw refused(NodeErrors.PLAYER_ELSEWHERE, "Join the network as ${moderator.name} first")
        }
        val server =
            sessions.get(case.playerUuid)?.value?.serverId
                ?: throw refused(NodeErrors.PLAYER_OFFLINE, "${case.playerName} is not online")
        val version = setHidden(worker.actor, moderator.uuid, true)
        val beside = TransferDestination.Beside(server, case.playerUuid, version)
        commands.transferPlayer(worker.actor, moderator.uuid, beside)
    }

    /** Returns the version of the profile that tells the nodes. */
    fun setHidden(
        actor: Actor,
        player: UUID,
        hidden: Boolean,
    ): Long =
        players.setHidden(player, hidden, clock.instant()).also {
            announcements.playerProfiles(actor, listOf(player))
        }

    private fun refused(
        code: String,
        message: String,
    ) = RefusedException(HttpStatus.CONFLICT, code, message)
}
