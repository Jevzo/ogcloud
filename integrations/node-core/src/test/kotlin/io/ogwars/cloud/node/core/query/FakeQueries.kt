package io.ogwars.cloud.node.core.query

import io.ogwars.cloud.contracts.node.v1.ChatRule
import io.ogwars.cloud.contracts.node.v1.GetPunishmentsResponse
import io.ogwars.cloud.contracts.node.v1.GroupInfo
import io.ogwars.cloud.contracts.node.v1.ListCasesResponse
import io.ogwars.cloud.contracts.node.v1.Npc
import io.ogwars.cloud.contracts.node.v1.PermissionGroup
import io.ogwars.cloud.contracts.node.v1.PlayerLocation
import io.ogwars.cloud.contracts.node.v1.PlayerProfile
import io.ogwars.cloud.contracts.node.v1.Portal
import io.ogwars.cloud.contracts.node.v1.PunishmentTemplate
import io.ogwars.cloud.contracts.node.v1.ResolveLoginRequest
import io.ogwars.cloud.contracts.node.v1.ResolveLoginResponse
import io.ogwars.cloud.contracts.node.v1.ServerInfo
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletableFuture.completedFuture

/** Answers queries from maps the test fills. */
class FakeQueries : NodeQueries {
    val servers = mutableListOf<ServerInfo>()
    val players = mutableListOf<PlayerLocation>()
    val profiles = mutableMapOf<UUID, PlayerProfile>()

    /** Profile answers the test completes itself; they win over [profiles]. */
    val pendingProfiles = mutableMapOf<UUID, CompletableFuture<PlayerProfile?>>()
    val permissionGroups = mutableMapOf<String, PermissionGroup>()
    val askedGroups = mutableListOf<String>()
    val groups = mutableListOf<GroupInfo>()
    val npcs = mutableListOf<Npc>()
    val portals = mutableListOf<Portal>()

    val chatRules = mutableListOf<ChatRule>()
    val templates = mutableListOf<PunishmentTemplate>()
    val punishments = mutableMapOf<String, GetPunishmentsResponse>()

    var cases: ListCasesResponse = ListCasesResponse.getDefaultInstance()

    /** Whether the plugins' lookups fail, as while the gateway cannot be reached. */
    var down = false

    /** The answer to logins; null fails them like a gateway outage. */
    var login: ResolveLoginResponse? = null
    val logins = mutableListOf<ResolveLoginRequest>()

    override fun server(id: String): CompletableFuture<ServerInfo?> = lookup(servers.firstOrNull { it.serverId == id })

    override fun servers(groupId: String?): CompletableFuture<List<ServerInfo>> =
        lookup(servers.filter { groupId == null || it.groupId == groupId })

    override fun findPlayer(uuid: UUID): CompletableFuture<PlayerLocation?> =
        lookup(players.firstOrNull { it.playerUuid == uuid.toString() })

    override fun findPlayer(name: String): CompletableFuture<PlayerLocation?> =
        lookup(players.firstOrNull { it.playerName.equals(name, ignoreCase = true) })

    override fun players(serverId: String): CompletableFuture<List<PlayerLocation>> =
        completedFuture(players.filter { it.serverId == serverId || it.proxyId == serverId })

    override fun profile(player: UUID): CompletableFuture<PlayerProfile?> =
        pendingProfiles.remove(player) ?: completedFuture(profiles[player])

    override fun permissionGroup(id: String): CompletableFuture<PermissionGroup?> {
        askedGroups += id
        return completedFuture(permissionGroups[id])
    }

    override fun permissionGroups(): CompletableFuture<List<PermissionGroup>> =
        completedFuture(permissionGroups.values.toList())

    override fun groups(): CompletableFuture<List<GroupInfo>> = completedFuture(groups.toList())

    override fun npcs(groupId: String): CompletableFuture<List<Npc>> =
        completedFuture(
            npcs.filter {
                it.groupId ==
                    groupId
            },
        )

    override fun portals(groupId: String): CompletableFuture<List<Portal>> =
        lookup(portals.filter { it.groupId == groupId })

    override fun chatRules(): CompletableFuture<List<ChatRule>> = lookup(chatRules.toList())

    override fun punishmentTemplates(): CompletableFuture<List<PunishmentTemplate>> = lookup(templates.toList())

    override fun punishments(
        playerName: String,
        asking: UUID?,
    ): CompletableFuture<GetPunishmentsResponse?> = lookup(punishments[playerName])

    override fun cases(moderator: UUID): CompletableFuture<ListCasesResponse> = lookup(cases)

    override fun resolveLogin(request: ResolveLoginRequest): CompletableFuture<ResolveLoginResponse> {
        logins += request
        return login?.let { completedFuture(it) }
            ?: CompletableFuture.failedFuture(IllegalStateException("gateway down"))
    }

    private fun <T> lookup(found: T): CompletableFuture<T> =
        if (down) CompletableFuture.failedFuture(IllegalStateException("gateway down")) else completedFuture(found)
}
