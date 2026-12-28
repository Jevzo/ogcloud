package io.ogwars.cloud.apitest

import io.ogwars.cloud.domain.permission.PermissionGroup
import io.ogwars.cloud.domain.permission.PlayerRank
import io.ogwars.cloud.domain.permission.RankDisplay
import io.ogwars.cloud.domain.player.Player
import io.ogwars.cloud.domain.server.T0
import io.ogwars.cloud.domain.session.PlayerSession
import io.ogwars.cloud.domain.store.PermissionGroupStore
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.SessionStore
import java.time.Instant
import java.util.UUID

/** Players for API tests, unique per call because every API test shares one database. */
class TestPlayers(
    private val players: PlayerStore,
    private val ranks: PermissionGroupStore,
    private val sessions: SessionStore,
) {
    fun create(
        rank: String = DEFAULT_GROUP,
        seenAt: Instant? = T0,
    ): Player {
        val uuid = UUID.randomUUID()
        val name = "P${uuid.toString().filter(Char::isLetterOrDigit).take(SUFFIX)}"
        val held = PlayerRank(uuid, rank, null)
        return seenAt?.let { players.recordSeen(uuid, name, it, held) } ?: Player(uuid, name, held, 0, T0, T0)
    }

    /** A new rank that holds [nodes]. */
    fun rank(vararg nodes: String): String {
        val id = "rank-${UUID.randomUUID().toString().take(SUFFIX)}"
        val nothing = RankDisplay("", "", "", "")
        ranks.create(PermissionGroup(id, id, 0, nodes.associateWith { "" }, nothing, isDefault = false))
        return id
    }

    fun goOnline(
        player: Player,
        server: UUID? = null,
    ) {
        sessions.put(
            PlayerSession(player.uuid, player.name, UUID.randomUUID(), server, player.rank.groupId, 0, T0),
        )
    }

    companion object {
        const val DEFAULT_GROUP = "default"
        private const val SUFFIX = 8
    }
}
