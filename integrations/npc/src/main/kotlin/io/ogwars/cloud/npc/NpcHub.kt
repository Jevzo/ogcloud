package io.ogwars.cloud.npc

import io.ogwars.cloud.contracts.events.v1.ServerState
import io.ogwars.cloud.node.core.query.NodeQueries
import io.ogwars.cloud.node.core.runtime.NodePod
import io.ogwars.cloud.node.core.runtime.ServerRuntime
import io.ogwars.cloud.node.core.text.StoredTexts
import io.ogwars.cloud.sdk.RoutingStrategy
import io.ogwars.cloud.text.Placeholders
import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.text.toPlain
import java.lang.System.Logger.Level.WARNING
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import io.ogwars.cloud.contracts.events.v1.RoutingStrategy as ProtoRoutingStrategy
import io.ogwars.cloud.contracts.node.v1.Npc as ManagedNpc
import io.ogwars.cloud.contracts.node.v1.NpcAction as ManagedAction

/** Moves a player into a group, as the SDK's transfers do. */
fun interface GroupTransfer {
    fun transfer(
        player: UUID,
        groupId: String,
        strategy: RoutingStrategy?,
    )
}

/**
 * Every NPC on this server (D-0136): the group's managed NPCs and plugins' runtime NPCs, shown to players near them,
 * turning to those close by and running clicks. Safe from any thread: changes and moves take one lock.
 */
class NpcHub<C>(
    private val packets: NpcPackets<C>,
    private val queries: NodeQueries,
    private val groupId: String,
    private val transfers: GroupTransfer,
    private val scheduler: ScheduledExecutorService,
    private val clock: Clock,
    private val texts: StoredTexts,
    private val newId: () -> UUID = UUID::randomUUID,
) {
    private val shown = ConcurrentHashMap<String, ShownNpc>()
    private val managed = ConcurrentHashMap<String, ManagedNpc>()
    private val viewers = ConcurrentHashMap<UUID, Viewing<C>>()
    private val counts = ConcurrentHashMap<String, Pair<Int, Int>>()
    private val entityIds = AtomicInteger(FIRST_ENTITY_ID)
    private val log = System.getLogger(NpcHub::class.java.name)
    private val countRound =
        Runnable { runCatching(::refreshCounts).onFailure { log.log(WARNING, "Refreshing NPC counts failed", it) } }

    // Spawns and despawns for a viewer must follow the order of the changes, or a removed NPC could reappear.
    private val lock = Any()

    // Each reload asks after the previous one applied, so an older answer never lands last.
    private var lastReload: CompletableFuture<Unit> = CompletableFuture.completedFuture(Unit)

    /** What one player sees. */
    private class Viewing<C>(
        @Volatile var viewer: NpcViewer<C>,
    ) {
        val npcs: MutableSet<String> = ConcurrentHashMap.newKeySet()

        @Volatile var prepared = false
        var clickedAt: Instant? = null
    }

    /** The group's managed NPCs, as the commands list them. */
    fun managed(): List<ManagedNpc> = managed.values.sortedBy { it.npcId }

    /** A managed NPC by its id or a unique end of it, which `/ogcloud npc` shows as its name. */
    fun findManaged(reference: String): ManagedNpc? =
        managed[reference] ?: managed.values.filter { it.npcId.endsWith(reference, ignoreCase = true) }.singleOrNull()

    /** The managed NPC [from] looks at, within reach. */
    fun lookedAt(from: NpcLocation): ManagedNpc? {
        val yaw = Math.toRadians(from.yaw.toDouble())
        val pitch = Math.toRadians(from.pitch.toDouble())
        val dx = -sin(yaw) * cos(pitch)
        val dy = -sin(pitch)
        val dz = cos(yaw) * cos(pitch)
        return managed.values
            .filter { it.location.world == from.world }
            .map { npc ->
                val toX = npc.location.x - from.x
                val toY = npc.location.y + BODY_CENTER - (from.y + EYE_HEIGHT)
                val toZ = npc.location.z - from.z
                val distance = sqrt(toX * toX + toY * toY + toZ * toZ)
                npc to if (distance == 0.0) 1.0 else (toX * dx + toY * dy + toZ * dz) / distance
            }.filter { (npc, aim) -> aim >= AIM_PRECISION && reach(from, npc) }
            .maxByOrNull { it.second }
            ?.first
    }

    /** Loads the group's managed NPCs, on every Welcome and after any NPC update (D-0104). */
    fun reload(): CompletableFuture<Unit> =
        synchronized(lock) {
            lastReload =
                lastReload
                    .handle { _, _ -> }
                    .thenCompose { queries.npcs(groupId) }
                    .thenApply(::applyManaged)
            lastReload
        }

    /** [reload] for every NPC announcement and Welcome (D-0104); a failure is logged and the next one loads them. */
    fun refresh() {
        reload().whenComplete { _, error ->
            if (error !=
                null
            ) {
                log.log(WARNING, "Could not load the group's NPCs", error)
            }
        }
    }

    /** Starts refreshing the live counts the NPCs' text shows; a failed round is logged and the next one runs. */
    fun start() {
        scheduler.scheduleAtFixedRate(countRound, 0, COUNTS_EVERY.toMillis(), TimeUnit.MILLISECONDS)
    }

    /** A player joined, moved or changed world. */
    fun moved(viewer: NpcViewer<C>) =
        synchronized(lock) {
            val first = viewers.isEmpty()
            val viewing = viewers.computeIfAbsent(viewer.uuid) { Viewing(viewer) }.also { it.viewer = viewer }
            shown.values.forEach { npc -> sync(viewing, npc) }
            // Nobody counts for an empty server, so its first player's NPCs get their counts now.
            if (first) scheduler.execute(countRound)
        }

    /** The player's client dropped every entity, as after a respawn: their NPCs go out again; teams stay. */
    fun reset(viewer: NpcViewer<C>) =
        synchronized(lock) {
            viewers[viewer.uuid]?.npcs?.clear()
            moved(viewer)
        }

    /** [reset] where the player was last seen. */
    fun reset(player: UUID) {
        synchronized(lock) { viewers[player]?.let { reset(it.viewer) } }
    }

    fun left(player: UUID) {
        synchronized(lock) { viewers.remove(player) }
    }

    /**
     * A click on an entity; NPCs answer to players who see them and stand close, since a modified client can click any
     * id from anywhere. A short cooldown makes one click of the two packets some clients send.
     */
    fun clicked(
        player: UUID,
        entityId: Int,
        rightClick: Boolean,
    ) {
        val npc = shown.values.firstOrNull { it.bodyId == entityId || entityId in it.lineIds } ?: return
        if (synchronized(lock) { takesClick(player, npc) }) npc.spec.onClick(player, rightClick)
    }

    private fun takesClick(
        player: UUID,
        npc: ShownNpc,
    ): Boolean {
        val viewing = viewers[player]?.takeIf { npc.spec.id in it.npcs } ?: return false
        if (npc.spec.location.distanceSquared(viewing.viewer.location) > CLICK_REACH * CLICK_REACH) return false
        val now = clock.instant()
        val previous = viewing.clickedAt
        viewing.clickedAt = now
        return previous == null || Duration.between(previous, now) >= CLICK_COOLDOWN
    }

    /** Shows or replaces an NPC; runtime NPCs come through here too. */
    fun put(spec: NpcSpec): Unit =
        synchronized(lock) {
            val previous = shown[spec.id]
            val bodyId = previous?.bodyId ?: entityIds.getAndIncrement()
            // The profile name only has to be unique and at most 16 characters; the team hides it (NpcPackets.TEAM).
            val name = previous?.profileName ?: (PROFILE_PREFIX + bodyId.toString(Character.MAX_RADIX))
            val lineIds = lines(spec).indices.map { previous?.lineIds?.getOrNull(it) ?: entityIds.getAndIncrement() }
            val current = ShownNpc(spec, bodyId, previous?.profileId ?: newId(), name, lineIds)
            shown[spec.id] = current
            viewers.values.forEach { viewing ->
                if (previous != null &&
                    viewing.npcs.remove(spec.id)
                ) {
                    packets.despawn(viewing.viewer.connection, previous)
                }
                sync(viewing, current)
            }
        }

    fun remove(id: String) {
        synchronized(lock) {
            val npc = shown.remove(id) ?: return
            viewers.values.filter { it.npcs.remove(id) }.forEach { packets.despawn(it.viewer.connection, npc) }
        }
    }

    internal fun shownIds(): Set<String> = shown.keys.toSet()

    private fun sync(
        viewing: Viewing<C>,
        npc: ShownNpc,
    ) {
        val viewer = viewing.viewer
        val near =
            npc.spec.location.world == viewer.location.world &&
                npc.spec.location.distanceSquared(viewer.location) <= VIEW_DISTANCE * VIEW_DISTANCE
        when {
            near && viewing.npcs.add(npc.spec.id) -> spawn(viewing, npc)
            !near && viewing.npcs.remove(npc.spec.id) -> packets.despawn(viewer.connection, npc)
        }
        if (near && npc.spec.lookAtPlayers &&
            npc.spec.location.distanceSquared(viewer.location) <= LOOK_RADIUS * LOOK_RADIUS
        ) {
            val (yaw, pitch) = facing(npc.spec.location, viewer.location)
            packets.look(viewer.connection, npc, yaw, pitch)
        }
    }

    private fun spawn(
        viewing: Viewing<C>,
        npc: ShownNpc,
    ) {
        val connection = viewing.viewer.connection
        if (!viewing.prepared) {
            packets.prepare(connection)
            viewing.prepared = true
        }
        packets.spawn(connection, npc, lines(npc.spec))
        scheduler.schedule({ packets.unlist(connection, npc) }, UNLIST_AFTER.toMillis(), TimeUnit.MILLISECONDS)
    }

    private fun applyManaged(npcs: List<ManagedNpc>): Unit =
        synchronized(lock) {
            val now = npcs.associateBy { it.npcId }
            (managed.keys - now.keys).forEach { id ->
                managed.remove(id)
                remove(MANAGED + id)
            }
            now.values.filter { managed[it.npcId] != it }.forEach { npc ->
                managed[npc.npcId] = npc
                put(managedSpec(npc))
            }
            // Until the next round, players near an NPC that shows counts nobody asked for before would read "0".
            val uncounted = shown.values.any { npc -> npc.spec.countsOf?.let { !counts.containsKey(it) } == true }
            if (uncounted && viewers.isNotEmpty()) scheduler.execute(countRound)
        }

    private fun refreshCounts() {
        if (viewers.isEmpty()) return
        shown.values.mapNotNull { it.spec.countsOf }.toSet().forEach { group ->
            queries
                .servers(group)
                .thenAccept { servers ->
                    val running = servers.filter { it.state == ServerState.SERVER_STATE_RUNNING }
                    val now = running.sumOf { it.players } to running.size
                    if (counts.put(group, now) != now) rename(group)
                }.whenComplete { _, error ->
                    if (error != null) log.log(WARNING, "Could not count the servers of $group for NPCs", error)
                }
        }
    }

    private fun rename(group: String) =
        synchronized(lock) {
            shown.values.filter { it.spec.countsOf == group }.forEach { npc ->
                val texts = lines(npc.spec)
                viewers.values.filter { npc.spec.id in it.npcs }.forEach { viewing ->
                    npc.lineIds.zip(texts).forEach { (id, text) -> packets.rename(viewing.viewer.connection, id, text) }
                }
            }
        }

    /** The NPC's non-blank lines with the live counts filled in. */
    private fun lines(spec: NpcSpec): List<RichText> {
        val (players, servers) = spec.countsOf?.let(counts::get) ?: (0 to 0)
        // A line that shows nothing, as `<gold>` alone, gets no armor stand of its own.
        return listOf(spec.title, spec.subtitle)
            .map(texts::parse)
            .filter { it.toPlain().isNotBlank() }
            .map { it.fill(Placeholders.PLAYERS to players.toString(), Placeholders.SERVERS to servers.toString()) }
    }

    private fun managedSpec(npc: ManagedNpc): NpcSpec {
        val target = actionGroup(npc.rightClick) ?: actionGroup(npc.leftClick)
        return NpcSpec(
            MANAGED + npc.npcId,
            NpcLocation(
                npc.location.world,
                npc.location.x,
                npc.location.y,
                npc.location.z,
                npc.location.yaw,
                npc.location.pitch,
            ),
            npc.title,
            npc.subtitle,
            npc.skinTexture.takeIf(String::isNotEmpty)?.let { NpcSkin(it, npc.skinSignature) },
            npc.lookAtPlayers,
            { player, right -> (if (right) npc.rightClick else npc.leftClick).let { run(player, it) } },
            target.takeIf { showsCounts(npc.title) || showsCounts(npc.subtitle) },
        )
    }

    private fun showsCounts(text: String): Boolean =
        texts.parse(text).placeholders().any { it == Placeholders.PLAYERS || it == Placeholders.SERVERS }

    private fun run(
        player: UUID,
        action: ManagedAction,
    ) {
        if (!action.hasTransfer()) return
        transfers.transfer(player, action.transfer.groupId, action.transfer.routingStrategy.toSdk())
    }

    /** Null leaves the choice to the network, also for a strategy this version does not know. */
    private fun ProtoRoutingStrategy.toSdk(): RoutingStrategy? =
        when (this) {
            ProtoRoutingStrategy.ROUTING_STRATEGY_LEAST_FILLED -> RoutingStrategy.LEAST_FILLED
            ProtoRoutingStrategy.ROUTING_STRATEGY_MOST_FILLED -> RoutingStrategy.MOST_FILLED
            ProtoRoutingStrategy.ROUTING_STRATEGY_BALANCED -> RoutingStrategy.BALANCED
            ProtoRoutingStrategy.ROUTING_STRATEGY_ROUND_ROBIN -> RoutingStrategy.ROUND_ROBIN
            ProtoRoutingStrategy.ROUTING_STRATEGY_UNSPECIFIED, ProtoRoutingStrategy.UNRECOGNIZED -> null
        }

    private fun actionGroup(action: ManagedAction): String? = action.takeIf { it.hasTransfer() }?.transfer?.groupId

    private fun reach(
        from: NpcLocation,
        npc: ManagedNpc,
    ): Boolean {
        val at = NpcLocation(npc.location.world, npc.location.x, npc.location.y, npc.location.z)
        return at.distanceSquared(from) <= LOOK_REACH * LOOK_REACH
    }

    companion object {
        /** Ids of managed NPCs carry this prefix, so runtime NPCs cannot take them. */
        const val MANAGED = "managed:"
        const val RUNTIME = "runtime:"

        // Fake entities take ids far above the server's own counter.
        private const val FIRST_ENTITY_ID = 1_500_000_000
        private const val PROFILE_PREFIX = "ogcnpc"
        private const val VIEW_DISTANCE = 48.0
        private const val LOOK_RADIUS = 8.0
        private const val LOOK_REACH = 6.0

        // From feet to feet: the 5 blocks a creative player reaches, the eyes' height, and some lag.
        private const val CLICK_REACH = 8.0
        private const val EYE_HEIGHT = 1.62
        private const val BODY_CENTER = 0.9
        private const val AIM_PRECISION = 0.97
        private val CLICK_COOLDOWN: Duration = Duration.ofMillis(300)
        private val COUNTS_EVERY: Duration = Duration.ofSeconds(5)

        // 1.8 clients load the skin while the fake player is listed, so it leaves the tab list after a moment.
        private val UNLIST_AFTER: Duration = Duration.ofSeconds(2)

        /** Yaw and pitch that make an NPC at [from] look at the eyes of a player at [to]. */
        fun facing(
            from: NpcLocation,
            to: NpcLocation,
        ): Pair<Float, Float> {
            val dx = to.x - from.x
            val dy = to.y - from.y
            val dz = to.z - from.z
            val yaw = Math.toDegrees(atan2(-dx, dz)).toFloat()
            val pitch = Math.toDegrees(-atan2(dy, sqrt(dx * dx + dz * dz))).toFloat()
            return yaw to pitch
        }
    }
}

/** The hub a backend node runs: the pod's queries, group, scheduler and texts, with transfers through the SDK. */
fun <C> NodePod.npcHub(
    packets: NpcPackets<C>,
    runtime: () -> ServerRuntime,
): NpcHub<C> =
    NpcHub(
        packets,
        connection.queries,
        identity.groupId,
        { player, group, strategy -> runtime().api.transferPlayerToGroup(player, group, strategy) },
        scheduler,
        Clock.systemUTC(),
        texts,
    )
