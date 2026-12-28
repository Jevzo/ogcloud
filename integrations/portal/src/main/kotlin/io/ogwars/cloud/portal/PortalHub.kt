package io.ogwars.cloud.portal

import io.ogwars.cloud.contracts.node.v1.Portal
import io.ogwars.cloud.node.core.query.KeptList
import io.ogwars.cloud.node.core.query.NodeQueries
import io.ogwars.cloud.node.core.runtime.NodePod
import io.ogwars.cloud.node.core.runtime.ServerRuntime
import io.ogwars.cloud.node.core.runtime.later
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

        /** Where they last touched no portal, and the last place there that is sure to carry them. */
        var free: Position? = null
        var ground: Position? = null

        /** Where the last step but one began, and whether they were said to stand at its end. */
        var before: Position? = null
        var stood = false
        var enteredAt: Instant? = null
        var draft: PortalDraft? = null
        var redraws = false
    }

    /** Somebody walked into a portal, which [asks] for their move unless it did so a moment ago. */
    private class Entry(
        val player: UUID,
        val portal: ManagedPortal,
        val back: Position?,
        val asks: Boolean,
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

    /**
     * The same for whatever is at [at], as large as a horse. The game asks for the whole block, not for the thin surface
     * that takes players.
     */
    fun reaches(at: Position): Boolean {
        val there = filled[at.world] ?: return false
        return blocksOf(at.x - BODY_REACH..at.x + BODY_REACH).any { x ->
            blocksOf(at.y..at.y + BODY_HEIGHT).any { y ->
                blocksOf(at.z - BODY_REACH..at.z + BODY_REACH).any { z -> BlockPosition(x, y, z) in there }
            }
        }
    }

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
    fun moved(viewer: PortalViewer<C>) = look(viewer, walked = true)

    /** The same for a player whom something else put there, so they went through nothing on the way. */
    fun teleported(viewer: PortalViewer<C>) = look(viewer, walked = false)

    private fun look(
        viewer: PortalViewer<C>,
        walked: Boolean,
    ) {
        val entry =
            synchronized(lock) {
                val known = viewers[viewer.uuid]
                val viewing = known ?: Viewing(viewer).also { viewers[viewer.uuid] = it }
                val from = viewing.viewer.location
                viewing.viewer = viewer
                if (from.world != viewer.location.world) viewing.shown.clear()
                show(viewing, again = false)
                walk(viewing, from.takeIf { known != null && walked })
            } ?: return
        entry.back?.let { places.teleport(entry.player, it) }
        if (!entry.asks) return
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
        scheduler.later(AFTER_CLICK, "drawing after a click", log) {
            synchronized(lock) {
                viewers[player]?.let {
                    it.redraws = false
                    show(it, again = true, within = CLICK_REACH)
                }
            }
        }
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

    /** Whether [player] still sees [draft], which another one or their leaving ends. */
    fun shows(
        player: UUID,
        draft: PortalDraft,
    ): Boolean = synchronized(lock) { viewers[player]?.draft === draft }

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

    // One player at a time, so that nobody's step waits for the packets of all.
    private fun redraw() =
        synchronized(lock) { viewers.keys.toList() }.forEach { player ->
            synchronized(lock) { viewers[player]?.let { show(it, again = true) } }
        }

    /** Draws the portals [within] some blocks of a player that they do not see yet, or all of them [again]. */
    private fun show(
        viewing: Viewing<C>,
        again: Boolean,
        within: Double = VIEW,
    ) {
        val at = viewing.viewer.location
        val connection = viewing.viewer.connection
        portals.forEach { (id, portal) ->
            val open = id != viewing.draft?.replaces && (again || id !in viewing.shown)
            if (open && portal.surface.isWithin(within, at)) {
                viewing.shown[id] = portal.surface
                blocks.draw(connection, portal.surface)
            }
        }
        if (again) {
            viewing.draft
                ?.surface
                ?.takeIf { it.isWithin(within, at) }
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
            appear(viewing, at)
            return null
        }
        val touched = portals.filterValues { it.surface.touchedBetween(from, at) }
        val entered = touched.entries.firstOrNull { it.key !in viewing.inside }
        viewing.inside.retainAll(touching(at))
        if (touched.isEmpty()) step(viewing, from, at)
        if (entered == null || viewing.draft != null) return null
        val back = back(viewing, at)
        val asks = rested(viewing)
        if (asks) viewing.enteredAt = clock.instant()
        // Whom nothing can put back is asked for later, while they still stand in it.
        if (asks || back != null) viewing.inside += entered.key
        return Entry(viewing.viewer.uuid, entered.value, back, asks)
    }

    /** They are somewhere without having walked there. */
    private fun appear(
        viewing: Viewing<C>,
        at: Position,
    ) {
        viewing.inside.clear()
        viewing.inside += touching(at)
        viewing.free = at.takeIf { viewing.inside.isEmpty() }
        // Where a portal put them back to carries them, whatever their client said on the way.
        val known = viewing.ground?.takeIf { it.world == at.world && it.distanceSquared(at) < SAME_PLACE }
        viewing.ground = known ?: viewing.free?.takeIf { viewing.viewer.onGround }
        viewing.before = null
        viewing.stood = false
    }

    /**
     * A step that touched no portal. The game looks for the floor where a step begins, so past an edge they still "stand",
     * and Bukkit hears of it one step late: said twice in a row, it is true for where the step before began.
     */
    private fun step(
        viewing: Viewing<C>,
        from: Position,
        at: Position,
    ) {
        val stands = viewing.viewer.onGround
        viewing.free = at
        if (stands && viewing.stood) viewing.ground = viewing.before
        viewing.before = from
        viewing.stood = stands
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
        const val VIEW = 96.0
        const val LOOK_REACH = 32.0

        /** Further than any click reaches, so further than the server answers one. */
        const val CLICK_REACH = 8.0

        /** To each side of the middle, and up. */
        const val BODY_REACH = 0.8
        const val BODY_HEIGHT = 2.0
        const val SAME_PLACE = 1.0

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
