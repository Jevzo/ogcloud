package io.ogwars.cloud.portal

import io.ogwars.cloud.contracts.node.v1.Portal
import io.ogwars.cloud.node.core.query.KeptList
import io.ogwars.cloud.node.core.query.NodeQueries
import io.ogwars.cloud.node.core.runtime.NodePod
import io.ogwars.cloud.node.core.runtime.ServerRuntime
import io.ogwars.cloud.node.core.sdk.GroupTransfer
import io.ogwars.cloud.node.core.world.PlayerPlaces
import io.ogwars.cloud.node.core.world.Position
import java.lang.System.Logger.Level.WARNING
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** A portal of the group and the blocks its record describes. */
data class ManagedPortal(
    val record: Portal,
    val surface: PortalSurface,
)

/** What an admin paints, which they alone see; while it [replaces] a portal, they do not see that one. */
interface PortalDraft {
    val replaces: String?
    val surface: PortalSurface?
}

/**
 * The group's portals on this server (D-0361): drawn for the players near them, the world's own blocks left alone, and
 * moving whoever walks into one. Safe from any thread: changes and moves take one lock.
 */
class PortalHub<C>(
    private val blocks: PortalBlocks<C>,
    private val queries: NodeQueries,
    private val groupId: String,
    private val places: PlayerPlaces,
    private val transfers: GroupTransfer,
    private val scheduler: ScheduledExecutorService,
    private val clock: Clock,
) {
    private val viewers = HashMap<UUID, Viewing<C>>()

    // Replaced as a whole, since the server asks for them on its own threads for every body inside a portal.
    @Volatile private var portals: Map<String, ManagedPortal> = emptyMap()

    @Volatile private var filled: Map<String, Set<BlockPosition>> = emptyMap()
    private val lock = Any()
    private val kept = KeptList("the group's portals", { queries.portals(groupId) }, ::applyManaged)
    private val log = System.getLogger(PortalHub::class.java.name)

    private class Viewing<C>(
        var viewer: PortalViewer<C>,
    ) {
        /** What they were shown in this world, whose blocks their client keeps until it drops the chunk. */
        val shown = HashMap<String, PortalSurface>()

        /** Portals they stand in without having walked in, or that took them already. */
        val inside = HashSet<String>()

        /** Where they last touched no portal, and where they last stood there. */
        var free: Position? = null
        var ground: Position? = null
        var enteredAt: Instant? = null
        var draft: PortalDraft? = null
        var redraws = false
    }

    /** Somebody walked into a portal. */
    private class Entry(
        val player: UUID,
        val portal: ManagedPortal,
        val back: Position?,
    )

    /** The group's portals, as the commands list them. */
    fun managed(): List<ManagedPortal> = portals.values.sortedBy { it.record.name.lowercase() }

    fun find(name: String): ManagedPortal? =
        portals.values.firstOrNull { it.record.name.equals(name, ignoreCase = true) }

    /** The portal a player at [eye] looks at, within reach. */
    fun lookedAt(eye: Position): ManagedPortal? =
        portals.values
            .mapNotNull { portal -> portal.surface.lookedAt(eye, LOOK_REACH)?.let { portal to it } }
            .minByOrNull { it.second }
            ?.first

    /** Whether a block of a world belongs to one of the portals, so Minecraft's own effect has no place there. */
    fun fills(
        world: String,
        block: BlockPosition,
    ): Boolean = filled[world]?.contains(block) == true

    /** The same for somebody who stands at [at]. */
    fun touchedAt(at: Position): Boolean = portals.values.any { it.surface.touchedAt(at) }

    fun reload(): CompletableFuture<Unit> = kept.reload()

    /** [reload] for every announcement of a portal and every Welcome. */
    fun refresh() = kept.refresh()

    /** Starts drawing the portals again and again, which mends what the server or a loaded chunk overwrote. */
    fun start() {
        val round =
            Runnable { runCatching(::redraw).onFailure { log.log(WARNING, "Drawing the portals failed", it) } }
        scheduler.scheduleAtFixedRate(round, REDRAW_EVERY.toMillis(), REDRAW_EVERY.toMillis(), TimeUnit.MILLISECONDS)
    }

    /** A player joined, moved or changed world. */
    fun moved(viewer: PortalViewer<C>) {
        val entry =
            synchronized(lock) {
                val viewing = viewers[viewer.uuid]
                if (viewing == null) {
                    val first = Viewing(viewer).also { viewers[viewer.uuid] = it }
                    show(first, again = false)
                    walk(first, null)
                } else {
                    val from = viewing.viewer.location
                    viewing.viewer = viewer
                    if (from.world != viewer.location.world) viewing.shown.clear()
                    show(viewing, again = false)
                    walk(viewing, from)
                }
            } ?: return
        entry.back?.let { places.teleport(entry.player, it) }
        val target = entry.portal.record.target
        transfers.transfer(entry.player, target.groupId, target.routingStrategy)
    }

    /** A player came back to life: they did not walk there, and their client dropped what it was shown. */
    fun respawned(viewer: PortalViewer<C>) {
        val draft = synchronized(lock) { viewers.remove(viewer.uuid)?.draft }
        moved(viewer)
        draft?.let { drafts(viewer.uuid, it) }
    }

    fun left(player: UUID) {
        synchronized(lock) { viewers.remove(player) }
    }

    /** The server answers a click on a drawn block with what it has there, so the portals go out again behind it. */
    fun clicked(player: UUID) {
        val again =
            synchronized(lock) {
                val viewing = viewers[player]?.takeUnless { it.redraws } ?: return
                viewing.redraws = viewing.shown.isNotEmpty() || viewing.draft != null
                viewing.redraws
            }
        if (!again) return
        scheduler.schedule(
            {
                synchronized(lock) {
                    viewers[player]?.let {
                        it.redraws = false
                        show(it, again = true)
                    }
                }
            },
            AFTER_CLICK.toMillis(),
            TimeUnit.MILLISECONDS,
        )
    }

    /** From now on [player] sees [draft] too, and no portal takes them. */
    fun drafts(
        player: UUID,
        draft: PortalDraft,
    ): Unit =
        synchronized(lock) {
            val viewing = viewers[player] ?: return
            viewing.draft?.let { clear(viewing, it) }
            viewing.draft = draft
            show(viewing, again = true)
        }

    /** What stood in the place of [draft] shows again, if [player] did not start another one meanwhile. */
    fun ended(
        player: UUID,
        draft: PortalDraft,
    ): Unit =
        synchronized(lock) {
            val viewing = viewers[player]?.takeIf { it.draft === draft } ?: return
            viewing.draft = null
            clear(viewing, draft)
            // Whoever stands in it now did not walk in.
            viewing.inside += touching(viewing.viewer.location)
            show(viewing, again = true)
        }

    private fun clear(
        viewing: Viewing<C>,
        draft: PortalDraft,
    ) {
        draft.surface?.let { restore(viewing, it) }
    }

    /** Shows the world's own blocks where [gone] was, but for those another portal fills. */
    private fun restore(
        viewing: Viewing<C>,
        gone: PortalSurface,
    ) {
        val open = gone.blocks - filled[gone.world].orEmpty()
        if (open.isNotEmpty()) blocks.restore(viewing.viewer.connection, gone.world, open)
    }

    private fun redraw() = synchronized(lock) { viewers.values.forEach { show(it, again = true) } }

    /** Draws the portals near a player that they do not see yet, or all of them [again]. */
    private fun show(
        viewing: Viewing<C>,
        again: Boolean,
    ) {
        val at = viewing.viewer.location
        val connection = viewing.viewer.connection
        portals.forEach { (id, portal) ->
            val near = portal.surface.world == at.world && portal.surface.center.distanceSquared(at) <= VIEW * VIEW
            if (near && id != viewing.draft?.replaces && (again || id !in viewing.shown)) {
                viewing.shown[id] = portal.surface
                blocks.draw(connection, portal.surface)
            }
        }
        if (again) {
            viewing.draft
                ?.surface
                ?.takeIf { it.world == at.world }
                ?.let { blocks.draw(connection, it) }
        }
    }

    /** What comes of a player's way [from] where they were to where they are. */
    private fun walk(
        viewing: Viewing<C>,
        from: Position?,
    ): Entry? {
        val at = viewing.viewer.location
        // Whoever came by a teleport or a respawn did not walk in.
        if (from == null || from.world != at.world || from.distanceSquared(at) > STRIDE * STRIDE) {
            viewing.inside.clear()
            viewing.inside += touching(at)
            viewing.free = at.takeIf { viewing.inside.isEmpty() }
            viewing.ground = viewing.free?.takeIf { viewing.viewer.onGround }
            return null
        }
        val touched = portals.filterValues { it.surface.touchedBetween(from, at) }
        val entered = touched.entries.firstOrNull { it.key !in viewing.inside }
        viewing.inside.retainAll(touching(at))
        if (touched.isEmpty()) {
            viewing.free = at
            if (viewing.viewer.onGround) viewing.ground = at
        }
        if (entered == null || viewing.draft != null || !rested(viewing)) return null
        viewing.enteredAt = clock.instant()
        viewing.inside += entered.key
        return Entry(viewing.viewer.uuid, entered.value, back(viewing, at))
    }

    /**
     * Back to where they stood before it, so with no room there nobody is stuck in the portal, and a world that is saved
     * does not send them off again at their next join.
     */
    private fun back(
        viewing: Viewing<C>,
        at: Position,
    ): Position? =
        (viewing.ground?.takeIf { it.distanceSquared(at) <= STRIDE * STRIDE } ?: viewing.free)
            ?.copy(yaw = at.yaw, pitch = at.pitch)

    private fun rested(viewing: Viewing<C>): Boolean =
        viewing.enteredAt?.let { Duration.between(it, clock.instant()) >= REST } ?: true

    private fun touching(at: Position): Set<String> = portals.filterValues { it.surface.touchedAt(at) }.keys

    private fun applyManaged(records: List<Portal>): Unit =
        synchronized(lock) {
            val before = portals
            val now =
                records
                    .mapNotNull { record -> record.surface()?.let { ManagedPortal(record, it) } }
                    .associateBy { it.record.portalId }
            portals = now
            filled =
                now.values.groupBy({ it.surface.world }, { it.surface.blocks }).mapValues { it.value.flatten().toSet() }
            val moved = before.filter { (id, old) -> now[id]?.record?.place != old.record.place }.keys
            viewers.values.forEach { viewing ->
                viewing.inside -= moved
                // Nobody is taken by a portal that came to where they stand.
                viewing.inside += touching(viewing.viewer.location)
                moved.mapNotNull(viewing.shown::remove).forEach { restore(viewing, it) }
                show(viewing, again = false)
            }
        }

    private companion object {
        /** From the portal's middle, whose edge may be 45 blocks from it. */
        const val VIEW = 96.0
        const val LOOK_REACH = 32.0

        /** Further than anybody moves between two looks; what is more is a teleport. */
        const val STRIDE = 10.0

        /** Soon enough for the eye, after the server's answer to the click. */
        val AFTER_CLICK: Duration = Duration.ofMillis(100)
        val REDRAW_EVERY: Duration = Duration.ofSeconds(2)

        /** A move takes a moment, and somebody who still walks shall not ask for it again and again. */
        val REST: Duration = Duration.ofSeconds(3)
    }
}

/** The hub a backend node runs, with transfers through the SDK. */
fun <C> NodePod.portalHub(
    blocks: PortalBlocks<C>,
    places: PlayerPlaces,
    runtime: () -> ServerRuntime,
): PortalHub<C> =
    PortalHub(
        blocks,
        connection.queries,
        identity.groupId,
        places,
        GroupTransfer.through(runtime),
        scheduler,
        Clock.systemUTC(),
    )
