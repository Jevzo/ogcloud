package io.ogwars.cloud.controller.readmodel

import io.ogwars.cloud.contracts.events.v1.NodeBroadcast
import io.ogwars.cloud.controller.lifecycle.update
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.moderation.ChatRule
import io.ogwars.cloud.domain.npc.Npc
import io.ogwars.cloud.domain.permission.PermissionGroup
import io.ogwars.cloud.domain.permission.PlayerRank
import io.ogwars.cloud.domain.permission.RankDisplay
import io.ogwars.cloud.domain.player.Player
import io.ogwars.cloud.domain.portal.Portal
import io.ogwars.cloud.domain.privacy.FormerName
import io.ogwars.cloud.domain.store.ChatRuleStore
import io.ogwars.cloud.domain.store.NpcStore
import io.ogwars.cloud.domain.store.PermissionGroupStore
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.PortalStore
import io.ogwars.cloud.domain.store.Revisioned
import java.time.Instant
import java.util.UUID

class RecordingBroadcasts : NodeBroadcasts {
    val sent = mutableListOf<NodeBroadcast>()

    override fun send(
        subjectId: String,
        update: NodeBroadcast.Builder.() -> Unit,
    ) {
        sent +=
            NodeBroadcast
                .newBuilder()
                .setSubjectId(subjectId)
                .apply(update)
                .build()
    }
}

fun permissionGroup(
    id: String,
    isDefault: Boolean = false,
    permissions: Map<String, String> = emptyMap(),
) = PermissionGroup(id, id.replaceFirstChar(Char::uppercase), weight = 0, permissions, RankDisplay(), isDefault)

class InMemoryPermissionGroupStore(
    vararg groups: PermissionGroup,
) : PermissionGroupStore {
    private val groups = groups.associate { it.id to Revisioned(it, 1L) }.toMutableMap()

    override fun findAll() = groups.values.toList()

    override fun find(id: String) = groups[id]

    override fun findDefault() = groups.values.single { it.value.isDefault }

    override fun create(group: PermissionGroup) {
        groups[group.id] = Revisioned(group, 1L)
    }

    override fun update(
        expectedVersion: Long,
        group: PermissionGroup,
    ) {
        groups.update(group.id, expectedVersion, group)
    }

    override fun delete(id: String): List<UUID> {
        groups.remove(id)
        return emptyList()
    }
}

class InMemoryNpcStore : NpcStore {
    private val npcs = mutableMapOf<UUID, Revisioned<Npc>>()

    override fun findAll() = npcs.values.toList()

    override fun findByGroup(groupId: GroupId) = findAll().filter { it.value.groupId == groupId }

    override fun find(id: UUID) = npcs[id]

    override fun create(npc: Npc) {
        npcs[npc.id] = Revisioned(npc, 0)
    }

    override fun update(
        expectedVersion: Long,
        npc: Npc,
    ) = npcs.update(npc.id, expectedVersion, npc)

    override fun delete(id: UUID) {
        npcs.remove(id)
    }
}

class InMemoryPortalStore : PortalStore {
    private val portals = mutableMapOf<UUID, Revisioned<Portal>>()

    override fun findAll() = portals.values.toList()

    override fun findByGroup(groupId: GroupId) = findAll().filter { it.value.groupId == groupId }

    override fun find(id: UUID) = portals[id]

    override fun create(portal: Portal) {
        portals[portal.id] = Revisioned(portal, 0)
    }

    override fun update(
        expectedVersion: Long,
        portal: Portal,
    ) = portals.update(portal.id, expectedVersion, portal)

    override fun delete(id: UUID) {
        portals.remove(id)
    }
}

class InMemoryPlayerStore : PlayerStore {
    private val players = mutableMapOf<UUID, Player>()

    override fun find(uuid: UUID) = players[uuid]

    override fun findByName(name: String) = players.values.find { it.name.equals(name, ignoreCase = true) }

    override fun names(uuids: Collection<UUID>) = players.filterKeys { it in uuids }.mapValues { it.value.name }

    override fun delete(uuid: UUID) = players.remove(uuid) != null

    override fun formerNames(uuid: UUID) = emptyList<FormerName>()

    override fun list(
        namePrefix: String?,
        after: UUID?,
        limit: Int,
        rank: String?,
    ) = players.values
        .filter { namePrefix == null || it.name.startsWith(namePrefix, ignoreCase = true) }
        .filter { after == null || it.uuid > after }
        .filter { rank == null || it.rank.groupId == rank }
        .sortedBy { it.uuid }
        .take(limit)

    override fun search(
        namePrefix: String,
        limit: Int,
    ) = players.values
        .filter { it.name.startsWith(namePrefix, ignoreCase = true) }
        .sortedWith(compareBy({ !it.name.equals(namePrefix, ignoreCase = true) }, { -it.lastSeenAt.toEpochMilli() }))
        .take(limit)

    override fun recordSeen(
        uuid: UUID,
        name: String,
        at: Instant,
        defaultRank: PlayerRank,
    ): Player {
        val player = players[uuid]?.copy(name = name, lastSeenAt = at) ?: Player(uuid, name, defaultRank, 0, at, at)
        players[uuid] = player
        return player
    }

    override fun recordLeft(
        uuid: UUID,
        at: Instant,
    ) {
        players.computeIfPresent(uuid) { _, player -> player.copy(lastSeenAt = maxOf(player.lastSeenAt, at)) }
    }

    override fun setReportNotices(
        uuid: UUID,
        shown: Boolean,
    ) {
        players.computeIfPresent(uuid) { _, player ->
            player.copy(reportNotices = shown, rankVersion = player.rankVersion + 1)
        }
    }

    override fun setHidden(
        uuid: UUID,
        hidden: Boolean,
        at: Instant,
    ): Long {
        val player = players.getValue(uuid)
        val updated = player.copy(hiddenSince = at.takeIf { hidden }, rankVersion = player.rankVersion + 1)
        players[uuid] = updated
        return updated.rankVersion
    }

    override fun updateRank(rank: PlayerRank): Long {
        val player = players.getValue(rank.playerUuid)
        val updated = player.copy(rank = rank, rankVersion = player.rankVersion + 1)
        players[rank.playerUuid] = updated
        return updated.rankVersion
    }

    override fun resetExpiredRank(
        playerUuid: UUID,
        defaultGroupId: String,
        now: Instant,
    ): Long? {
        val player = players[playerUuid]?.takeIf { it.rank.isExpired(now) } ?: return null
        return updateRank(PlayerRank(playerUuid, defaultGroupId, null))
    }

    override fun withExpiredRanks(
        now: Instant,
        limit: Int,
    ) = players.values.filter { it.rank.isExpired(now) }.take(limit)
}

class InMemoryChatRuleStore : ChatRuleStore {
    private val rules = mutableMapOf<UUID, Revisioned<ChatRule>>()

    override fun findAll() = rules.values.sortedBy { it.value.name }

    override fun find(id: UUID) = rules[id]

    override fun create(rule: ChatRule) {
        rules[rule.id] = Revisioned(rule, 0)
    }

    override fun update(
        expectedVersion: Long,
        rule: ChatRule,
    ) = rules.update(rule.id, expectedVersion, rule)

    override fun delete(id: UUID) {
        rules.remove(id)
    }
}
