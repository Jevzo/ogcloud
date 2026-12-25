package io.ogwars.cloud.node.core.state

import io.ogwars.cloud.contracts.events.v1.GroupType
import io.ogwars.cloud.contracts.events.v1.ServerLifecycleChanged
import io.ogwars.cloud.contracts.events.v1.ServerState
import io.ogwars.cloud.contracts.node.v1.ServerInfo
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** A backend a proxy can send players to. */
data class Backend(
    val id: String,
    val displayName: String,
    val groupId: String,
    val groupType: GroupType,
    val host: String,
    val port: Int,
    val maxPlayers: Int,
    /** Its native Minecraft protocol, for ViaVersion (D-0133). */
    val protocol: Int,
    /** A draining backend keeps its players but takes no new ones. */
    val draining: Boolean,
)

/**
 * The backends a proxy knows: the Welcome's list, then lifecycle events, and full lists that repair what a lost event
 * left wrong. RUNNING backends with an address are registered, DRAINING ones stay without new players, stopping ones go.
 */
class ServerDirectory(
    private val listener: Listener,
) {
    /** The proxy registers and unregisters backends with its platform. */
    interface Listener {
        fun registered(backend: Backend)

        fun unregistered(backend: Backend)
    }

    private val backends = ConcurrentHashMap<String, Backend>()
    private val lock = ReentrantLock()

    // Counts the events; each server's last one, to tell which came after a list was asked for.
    private var changes = 0L
    private val changedAt = mutableMapOf<String, Long>()
    private var reconciledAt = 0L

    /** Backends the last full list did not name. */
    private var missing = emptySet<String>()

    /** Replaces everything with the Welcome's list; backends missing from it are gone. */
    fun reset(servers: List<ServerInfo>) =
        lock.withLock {
            changedAt.clear()
            missing = emptySet()
            reconciledAt = ++changes
            replace(servers) { false }
        }

    fun apply(event: ServerLifecycleChanged) {
        if (event.groupType == GroupType.GROUP_TYPE_PROXY) return
        lock.withLock {
            changedAt[event.serverId] = ++changes
            when (event.state) {
                ServerState.SERVER_STATE_RUNNING, ServerState.SERVER_STATE_DRAINING -> event.toBackend()?.let(::put)
                ServerState.SERVER_STATE_STOPPING, ServerState.SERVER_STATE_STOPPED -> remove(event.serverId)
                else -> Unit
            }
        }
    }

    /** How far the events are, to be read before a full list is asked for and passed to [reconcile] with it. */
    fun changes(): Long = lock.withLock { changes }

    /**
     * Applies the full list asked for at [asked]: a lost event would leave its server wrong until the next Welcome. What
     * an event changed since then stays, as the list may be older. While the controller rebuilds records that Valkey lost,
     * running servers are missing for a moment or named as starting: only one missing twice in a row is gone, and a list
     * without any backend says nothing.
     */
    fun reconcile(
        servers: List<ServerInfo>,
        asked: Long,
    ) {
        if (servers.none { it.toBackend() != null }) return
        lock.withLock {
            if (asked < reconciledAt) return
            reconciledAt = asked
            changedAt.values.removeIf { it <= asked }
            val states = servers.associate { it.serverId to it.state }
            val missingBefore = missing
            missing = backends.keys - states.keys
            replace(servers) { id ->
                id in changedAt || states[id] in NOT_RUNNING_YET || (id in missing && id !in missingBefore)
            }
        }
    }

    private fun replace(
        servers: List<ServerInfo>,
        keep: (String) -> Boolean,
    ) {
        val listed = servers.mapNotNull { it.toBackend() }.associateBy { it.id }
        (backends.keys - listed.keys).filterNot(keep).forEach(::remove)
        listed.values.filterNot { keep(it.id) }.forEach(::put)
    }

    operator fun get(id: String): Backend? = backends[id]

    fun byDisplayName(name: String): Backend? =
        backends.values.firstOrNull {
            it.displayName.equals(name, ignoreCase = true)
        }

    /** A backend by id or display name, as admins type them. */
    fun find(nameOrId: String): Backend? = get(nameOrId) ?: byDisplayName(nameOrId)

    fun ofGroup(groupId: String): List<Backend> = backends.values.filter { it.groupId == groupId }

    fun all(): List<Backend> = backends.values.toList()

    private fun put(backend: Backend) {
        val previous = backends.put(backend.id, backend)
        // Only a new address needs registering again; a drain flag is the directory's own business.
        if (previous == null || previous.host != backend.host || previous.port != backend.port) {
            listener.registered(backend)
        }
    }

    private fun remove(id: String) {
        backends.remove(id)?.let(listener::unregistered)
    }

    private fun ServerInfo.toBackend(): Backend? =
        backendOf(serverId, displayName, groupId, groupType, host, port, maxPlayers, protocol, state)

    private fun ServerLifecycleChanged.toBackend(): Backend? =
        backendOf(serverId, displayName, groupId, groupType, host, port, maxPlayers, protocol, state)

    private fun backendOf(
        id: String,
        displayName: String,
        groupId: String,
        groupType: GroupType,
        host: String,
        port: Int,
        maxPlayers: Int,
        protocol: Int,
        state: ServerState,
    ): Backend? {
        val routable = state == ServerState.SERVER_STATE_RUNNING || state == ServerState.SERVER_STATE_DRAINING
        if (!routable || host.isEmpty() || groupType == GroupType.GROUP_TYPE_PROXY) return null
        return Backend(
            id,
            displayName,
            groupId,
            groupType,
            host,
            port,
            maxPlayers,
            protocol,
            state == ServerState.SERVER_STATE_DRAINING,
        )
    }

    private companion object {
        val NOT_RUNNING_YET =
            setOf(
                ServerState.SERVER_STATE_REQUESTED,
                ServerState.SERVER_STATE_PREPARING,
                ServerState.SERVER_STATE_STARTING,
            )
    }
}
