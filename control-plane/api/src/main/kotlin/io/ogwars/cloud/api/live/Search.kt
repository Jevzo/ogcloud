package io.ogwars.cloud.api.live

import io.ogwars.cloud.api.web.callerPermissions
import io.ogwars.cloud.domain.common.compactHex
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.ServerStateStore
import io.ogwars.cloud.domain.store.SessionStore
import io.ogwars.cloud.domain.user.ApiPermission
import org.springframework.stereotype.Service
import java.time.Clock

/** The dashboard's quick search over groups, servers and players; each section needs its area's read permission. */
@Service
class Search(
    private val groups: GroupStore,
    private val servers: ServerStateStore,
    private val players: PlayerStore,
    private val sessions: SessionStore,
    private val clock: Clock,
) {
    fun find(query: String): SearchResult {
        val term = query.trim().lowercase()
        require(term.length >= MIN_TERM) { "Search for at least $MIN_TERM characters" }
        val granted = callerPermissions()
        return SearchResult(
            groups = section(granted, ApiPermission.GROUPS_READ) { groups(term) },
            servers = section(granted, ApiPermission.SERVERS_READ) { servers(term) },
            players = section(granted, ApiPermission.PLAYERS_READ) { players(term) },
        )
    }

    private fun groups(term: String) =
        groups
            .findAll()
            .map { it.value.id.value }
            .filter { term in it }
            .take(MAX_HITS)

    /** By the name everybody sees, the pod's name, or the start of the id, with or without its dashes. */
    private fun servers(term: String): List<ServerView> {
        val id = term.replace("-", "")
        return servers
            .listAll()
            .map { it.value }
            .filter {
                term in it.displayName || term in it.podName || (id.isNotEmpty() && it.id.compactHex().startsWith(id))
            }.take(MAX_HITS)
            .map { it.toView(clock.instant()) }
    }

    private fun players(term: String): List<PlayerSummary> {
        val hits = players.search(term, MAX_HITS)
        val online = sessions.findAll(hits.map { it.uuid })
        return hits.map { PlayerSummary(it.uuid, it.name, it.uuid in online) }
    }

    private fun <T> section(
        granted: Set<String>,
        permission: ApiPermission,
        hits: () -> List<T>,
    ): List<T>? = if (permission.scope in granted) hits() else null

    private companion object {
        const val MIN_TERM = 2
        const val MAX_HITS = 10
    }
}
