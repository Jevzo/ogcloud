package io.ogwars.cloud.node.core.permission

import io.ogwars.cloud.contracts.events.v1.PermissionGroupUpdated
import io.ogwars.cloud.contracts.events.v1.PlayerPermissionsUpdated
import io.ogwars.cloud.contracts.node.v1.PermissionGroup
import io.ogwars.cloud.contracts.node.v1.PlayerProfile
import io.ogwars.cloud.node.core.query.NodeQueries
import io.ogwars.cloud.text.GrantedNodes
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentMap

/** A player's rank as nodes apply it: their profile and their permission group. */
data class Rank(
    val profile: PlayerProfile,
    val group: PermissionGroup,
) {
    // Plugins ask many times a tick, so the nodes are prepared once.
    private val nodes = GrantedNodes(group.permissionsList)

    fun grants(node: String): Boolean = nodes.grants(node)

    /** Whether it says nothing new next to [held], whatever OgCloud knew then of where the player is. */
    fun isAs(held: Rank?): Boolean =
        held != null && group == held.group && profile.withoutPlace() == held.profile.withoutPlace()

    /** This one with what it lacks and [held] still tells: a newer copy of the group, and that somebody hides. */
    fun over(held: Rank): Rank =
        when {
            profile.elsewhere && !held.profile.elsewhere && profile.version == held.profile.version -> held.over(this)
            else -> copy(profile = profile.hiddenAs(held.profile), group = group.newer(held.group))
        }

    private fun PlayerProfile.hiddenAs(held: PlayerProfile) =
        if (elsewhere && held.hidden) toBuilder().setHidden(true).build() else this

    private fun PermissionGroup.newer(other: PermissionGroup) = if (other.isNewerThan(this)) other else this

    private fun PlayerProfile.withoutPlace() = if (elsewhere) toBuilder().clearElsewhere().build() else this
}

private fun PermissionGroup.isNewerThan(other: PermissionGroup): Boolean =
    permissionGroupId == other.permissionGroupId && version > other.version

/** What OgCloud says about a permission; [DEFAULT] leaves it to the platform, e.g. with the permission system off. */
enum class Decision { ALLOW, DENY, DEFAULT }

/**
 * Ranks of the players on this node, loaded from the gateway's read models on join and refreshed by broadcasts.
 * Updates older than the held version are ignored; loads that failed are tried again by [reloadPending].
 */
class PermissionCache(
    private val queries: NodeQueries,
    private val clock: Clock,
) {
    private val ranks: ConcurrentMap<UUID, Rank> = ConcurrentHashMap()

    // Since when each player is here. A rank that finishes loading after its player left is dropped.
    private val present: ConcurrentMap<UUID, Instant> = ConcurrentHashMap()

    // Present players whose rank could not be loaded or refreshed, e.g. while the gateway was unreachable, or came
    // without all of it, since OgCloud did not see them here yet.
    private val pending = ConcurrentHashMap.newKeySet<UUID>()

    fun rank(player: UUID): Rank? = ranks[player]

    /** True for the first moments of a player whose rank is still on its way. */
    fun isAwaiting(player: UUID): Boolean = player !in ranks && present[player]?.let(::isRecent) == true

    private fun isRecent(joined: Instant) = clock.instant().isBefore(joined.plus(SETTLING))

    /**
     * Loads [player]'s rank; a proxy passes the profile its login resolution returned, a backend asks the gateway.
     * Completes with null when the player left meanwhile or has no profile.
     */
    fun load(
        player: UUID,
        profile: PlayerProfile? = null,
    ): CompletableFuture<Rank?> {
        present[player] = clock.instant()
        return fetch(player, profile)
    }

    /**
     * Loads every player's rank again, since a change may have gone past this node: it goes to the server the player's
     * session names, which lags behind a switch, and nobody hears one while disconnected. Completes with those it changed.
     */
    fun reloadAll(): CompletableFuture<Set<UUID>> = reload(present.keys.toSet())

    /**
     * Tries the ranks again that failed to load or refresh, or are missing, and those of players who have just come:
     * what changed while they switched may have gone to the server they left. Completes with those it changed.
     */
    fun reloadPending(): CompletableFuture<Set<UUID>> =
        reload(pending + (present.keys - ranks.keys) + present.filterValues(::isRecent).keys)

    /** Loads the ranks again of those who have just come and of whom this node was not told all yet. */
    fun reloadArrivals(): CompletableFuture<Set<UUID>> =
        reload(present.filterValues(::isRecent).keys.filterTo(mutableSetOf()) { ranks[it]?.profile?.elsewhere == true })

    fun unload(player: UUID) {
        present.remove(player)
        pending.remove(player)
        ranks.remove(player)
    }

    fun decide(
        player: UUID,
        node: String,
        permissionSystemEnabled: Boolean,
    ): Decision {
        if (!permissionSystemEnabled) return Decision.DEFAULT
        val rank = ranks[player] ?: return Decision.DENY
        return if (rank.grants(node)) Decision.ALLOW else Decision.DENY
    }

    /** A player's rank changed; completes with the new rank when the player is here and the update is newer. */
    fun refresh(update: PlayerPermissionsUpdated): CompletableFuture<Rank?> {
        val player = UUID.fromString(update.playerUuid)
        // Also while the rank is still loading, or the older answer already on its way would stay.
        val older = ranks[player]?.let { update.version < it.profile.version } ?: false
        if (player !in present || older) return CompletableFuture.completedFuture(null)
        return fetch(player)
    }

    /** A permission group changed or went; completes with the players whose rank it changed. */
    fun refresh(update: PermissionGroupUpdated): CompletableFuture<Set<UUID>> {
        val holders = ranks.filterValues { it.group.permissionGroupId == update.permissionGroupId }.keys
        if (holders.isEmpty() || update.deleted) return CompletableFuture.completedFuture(emptySet())
        return queries
            .permissionGroup(update.permissionGroupId)
            .thenApply { group ->
                if (group == null) emptySet() else holders.filterTo(mutableSetOf()) { replaceGroup(it, group) }
            }.whenComplete { _, error -> if (error != null) pending += holders }
    }

    /** True when [player] still held the group and [group] is not older than their copy. */
    private fun replaceGroup(
        player: UUID,
        group: PermissionGroup,
    ): Boolean {
        var replaced = false
        ranks.computeIfPresent(player) { _, rank ->
            replaced = rank.group.permissionGroupId == group.permissionGroupId && !rank.group.isNewerThan(group)
            if (replaced) rank.copy(group = group) else rank
        }
        return replaced
    }

    private fun reload(players: Set<UUID>): CompletableFuture<Set<UUID>> {
        // Many players share few groups, and every node of a restarted gateway asks at once.
        val groups = ConcurrentHashMap<String, CompletableFuture<PermissionGroup?>>()
        val loads =
            players.map { player ->
                val held = ranks[player]
                fetch(player) { id -> groups.computeIfAbsent(id, queries::permissionGroup) }
                    .thenApply { rank -> player.takeIf { rank != null && !rank.isAs(held) } }
            }
        return CompletableFuture
            .allOf(*loads.toTypedArray())
            .thenApply { loads.mapNotNullTo(mutableSetOf()) { it.join() } }
    }

    // Only a join marks a player present, so a reload racing their quit cannot bring their rank back.
    private fun fetch(
        player: UUID,
        profile: PlayerProfile? = null,
        groupOf: (String) -> CompletableFuture<PermissionGroup?> = queries::permissionGroup,
    ): CompletableFuture<Rank?> {
        val loading = profile?.let { CompletableFuture.completedFuture(it) } ?: queries.profile(player)
        return loading
            .thenCompose { loaded ->
                if (loaded == null) {
                    CompletableFuture.completedFuture(null)
                } else {
                    groupOf(loaded.permissionGroupId).thenApply { group ->
                        group?.let { store(player, Rank(loaded, it)) }
                    }
                }
            }.whenComplete { rank, error ->
                val isWhole = error == null && rank != null && !rank.profile.elsewhere
                if (player in present && !isWhole) pending += player else pending -= player
            }
    }

    /** Keeps the newer of two concurrently loaded ranks, group and all, and nothing for a player who left. */
    private fun store(
        player: UUID,
        rank: Rank,
    ): Rank? =
        ranks.compute(player) { _, held ->
            when {
                player !in present -> null
                held == null -> rank
                held.profile.version > rank.profile.version -> held
                else -> rank.over(held)
            }
        }

    private companion object {
        val SETTLING: Duration = Duration.ofSeconds(10)
    }
}
