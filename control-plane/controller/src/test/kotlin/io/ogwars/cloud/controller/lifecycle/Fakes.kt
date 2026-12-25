package io.ogwars.cloud.controller.lifecycle

import io.ogwars.cloud.controller.kube.PodGateway
import io.ogwars.cloud.controller.kube.PodLabels
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.network.NetworkSettings
import io.ogwars.cloud.domain.scaling.ScalingLogEntry
import io.ogwars.cloud.domain.server.ServerState
import io.ogwars.cloud.domain.server.TransferTarget
import io.ogwars.cloud.domain.store.DeletedGroup
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.NetworkSettingsStore
import io.ogwars.cloud.domain.store.Revisioned
import io.fabric8.kubernetes.api.model.PersistentVolumeClaim
import io.fabric8.kubernetes.api.model.Pod
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class RecordingPodGateway : PodGateway {
    val created = mutableListOf<Pod>()
    val deleted = mutableListOf<Pair<String, Duration?>>()
    val safeToEvict = mutableMapOf<String, Boolean>()
    val claims = mutableListOf<PersistentVolumeClaim>()

    override fun create(pod: Pod) {
        created += pod
    }

    override fun delete(
        podName: String,
        grace: Duration?,
    ) {
        deleted += podName to grace
    }

    override fun setSafeToEvict(
        podName: String,
        safe: Boolean,
    ) {
        safeToEvict[podName] = safe
    }

    override fun ensureVolumeClaim(claim: PersistentVolumeClaim) {
        claims += claim
    }

    override fun list(): List<Pod> = created.filter { pod -> deleted.none { it.first == pod.metadata.name } }

    override fun listOf(groupId: GroupId): List<Pod> =
        list().filter { it.metadata.labels[PodLabels.GROUP] == groupId.value }

    override fun cordonedNodes(): Set<String> = emptySet()

    override fun listVolumeClaims(): List<PersistentVolumeClaim> = claims.toList()

    override fun deleteVolumeClaim(name: String) {
        claims.removeIf { it.metadata.name == name }
    }

    /** Pods the test says exist although their records ended. */
    val podGroups = mutableMapOf<UUID, GroupId>()

    override fun groupOfServerPod(serverId: UUID): GroupId? = podGroups[serverId]
}

// Informer threads record while the test thread reads.
class RecordingServerEvents : ServerEvents {
    val transitions = CopyOnWriteArrayList<Triple<ServerState, ServerState, String>>()

    /** Groups of newly requested servers, in request order. */
    val requestedGroups = CopyOnWriteArrayList<GroupId>()
    val transfers = CopyOnWriteArrayList<Pair<UUID, TransferTarget>>()

    /** Players and the proxies whose connection a newer login replaced. */
    val replacedLogins = CopyOnWriteArrayList<Pair<UUID, UUID>>()
    val pausedGroups = CopyOnWriteArrayList<GroupId>()
    val failedSaves = CopyOnWriteArrayList<Triple<GroupId, UUID, String>>()
    val scalings = CopyOnWriteArrayList<ScalingLogEntry>()

    override fun stateChanged(
        change: ServerChange,
        actor: Actor,
        reason: String,
    ) {
        transitions += Triple(change.before.state, change.after.state, reason)
        if (change.before == change.after &&
            change.after.state == ServerState.REQUESTED
        ) {
            requestedGroups += change.after.groupId
        }
    }

    override fun transferPlayers(
        fromServer: UUID,
        target: TransferTarget,
        reason: String,
    ) {
        transfers += fromServer to target
    }

    override fun loginReplaced(
        player: UUID,
        proxy: UUID,
    ) {
        replacedLogins += player to proxy
    }

    override fun crashLoopPaused(
        groupId: GroupId,
        failures: Int,
    ) {
        pausedGroups += groupId
    }

    override fun saveFailed(
        groupId: GroupId,
        serverId: UUID,
        reason: String,
    ) {
        failedSaves += Triple(groupId, serverId, reason)
    }

    override fun scalingDecided(entry: ScalingLogEntry) {
        scalings += entry
    }
}

/** A clock the test moves forward explicitly. */
class MutableClock(
    var now: Instant,
) : Clock() {
    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = this

    override fun instant(): Instant = now

    fun advance(by: Duration) {
        now = now.plus(by)
    }
}

class InMemoryGroupStore(
    groups: List<Group>,
) : GroupStore {
    private val groups = groups.associateBy { it.id }.toMutableMap()
    private val deleted = mutableMapOf<GroupId, Pair<Group, Instant>>()

    override fun findAll() = groups.values.map { Revisioned(it, 0) }

    override fun find(id: GroupId) = groups[id]?.let { Revisioned(it, 0) }

    override fun create(group: Group) {
        groups[group.id] = group
    }

    override fun update(
        expectedVersion: Long,
        group: Group,
    ) {
        groups[group.id] = group
    }

    override fun softDelete(
        id: GroupId,
        at: Instant,
    ): Boolean = groups.remove(id)?.let { deleted[id] = it to at } != null

    override fun restore(id: GroupId): Boolean = deleted.remove(id)?.let { groups[id] = it.first } != null

    override fun replaceTemplate(
        id: GroupId,
        from: UUID,
        to: UUID,
    ): Boolean {
        groups[id]?.takeIf { it.activeTemplateVersionId == from }?.let {
            groups[id] = it.copy(activeTemplateVersionId = to)
            return true
        }
        val (group, at) = deleted[id]?.takeIf { it.first.activeTemplateVersionId == from } ?: return false
        deleted[id] = group.copy(activeTemplateVersionId = to) to at
        return true
    }

    override fun allIds(): Set<GroupId> = groups.keys + deleted.keys

    override fun findDeleted(): List<DeletedGroup> =
        deleted.values
            .sortedBy {
                it.second
            }.map { DeletedGroup(it.first, it.second) }

    override fun deletedBefore(cutoff: Instant): List<GroupId> =
        deleted
            .filterValues {
                it.second.isBefore(cutoff)
            }.keys
            .toList()

    override fun purge(
        id: GroupId,
        deletedBefore: Instant,
    ): Boolean = deleted[id]?.takeIf { it.second.isBefore(deletedBefore) }?.let { deleted.remove(id) } != null
}

class InMemoryNetworkSettingsStore(
    settings: NetworkSettings,
) : NetworkSettingsStore {
    private var current = Revisioned(settings, 0)

    override fun load() = current

    override fun save(
        expectedVersion: Long,
        settings: NetworkSettings,
    ) {
        check(expectedVersion == current.revision) { "stale settings" }
        current = Revisioned(settings, current.revision + 1)
    }
}
