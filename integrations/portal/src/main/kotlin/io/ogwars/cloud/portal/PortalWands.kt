package io.ogwars.cloud.portal

import io.ogwars.cloud.contracts.node.v1.PortalPlace
import io.ogwars.cloud.node.core.command.prefixed
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.world.Position
import io.ogwars.cloud.text.PortalShape
import io.ogwars.cloud.text.RichText
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** What stands in a block of the world a player is in; called on the thread of their click only. */
typealias BlockLook = (BlockPosition) -> BlockKind

/** What to tell whoever clicked; null when they see it themselves. */
fun Stroke.reply(messages: Messages): RichText? =
    when (this) {
        Stroke.Blocked -> messages.prefixed(Message.PORTAL_DRAWING_BLOCKED)
        Stroke.OutOfReach -> messages.prefixed(Message.PORTAL_DRAWING_OUT_OF_REACH)
        Stroke.TooLarge -> messages.prefixed(Message.PORTAL_DRAWING_TOO_LARGE, "blocks" to PortalShape.MAX_SIDE)
        is Stroke.Changed -> null
    }

/** The portals admins are painting right now, one each (D-0361). */
class PortalWands<C>(
    private val hub: PortalHub<C>,
    private val blocks: PortalBlocks<C>,
    private val scheduler: ScheduledExecutorService,
    private val clock: Clock,
) {
    private val drawings = ConcurrentHashMap<UUID, Draft>()

    /** One admin's drawing; only their own thread paints, others read what is there. */
    private class Draft(
        val drawing: PortalDrawing,
        /** The portal it changes, if it is no new one. */
        val portal: ManagedPortal?,
        val look: LatestLook,
    ) : PortalDraft {
        override val replaces: String? get() = portal?.record?.portalId

        @Volatile override var surface: PortalSurface? = drawing.surface
        var clicked: Click? = null
    }

    private class Click(
        val right: Boolean,
        val at: Instant,
    )

    /** The blocks as the click at hand finds them. */
    private class LatestLook {
        var at: BlockLook = { BlockKind.Solid }
    }

    /** Starts a new portal in [world], or over again: an end portal when [flat], else a nether portal. */
    fun start(
        player: UUID,
        world: String,
        flat: Boolean,
    ) {
        val look = LatestLook()
        open(player, Draft(PortalDrawing(world, flat) { look.at(it) }, null, look))
    }

    /** Takes the blocks of [portal] back onto the wand. */
    fun edit(
        player: UUID,
        portal: ManagedPortal,
    ) {
        val look = LatestLook()
        open(player, Draft(PortalDrawing(portal.surface) { look.at(it) }, portal, look))
    }

    fun draws(player: UUID): Boolean = drawings.containsKey(player)

    /** The portal whose blocks [player] changes. */
    fun edited(player: UUID): ManagedPortal? = drawings[player]?.portal

    /** What [player] painted, as a record names it. */
    fun place(player: UUID): PortalPlace? = drawings[player]?.surface?.toPlace()

    /**
     * A click with the wand of a player at [eye]: a right click paints, a left click takes out. Null when there is nothing
     * to tell them, as while they hold the button and pass over something solid. Servers report some clicks twice.
     */
    fun clicked(
        player: UUID,
        connection: C,
        eye: Position,
        rightClick: Boolean,
        look: BlockLook,
    ): Stroke? {
        val draft = drawings[player]?.takeIf { it.drawing.world == eye.world } ?: return null
        draft.look.at = look
        val now = clock.instant()
        val goesOn = draft.clicked?.let { it.right == rightClick && Duration.between(it.at, now) < HELD } ?: false
        draft.clicked = Click(rightClick, now)
        val stroke = if (rightClick) draft.drawing.paint(eye, goesOn) else draft.drawing.erase(eye)
        draft.surface = draft.drawing.surface
        if (stroke is Stroke.Changed) show(connection, draft, stroke)
        return stroke.takeUnless { goesOn || it is Stroke.Changed }
    }

    /** Ends a drawing whose change is on its way; its blocks stay in view until the portal is there or [ARRIVES] passed. */
    fun sent(player: UUID) {
        val draft = drawings.remove(player) ?: return
        scheduler.schedule({ hub.ended(player, draft) }, ARRIVES.toMillis(), TimeUnit.MILLISECONDS)
    }

    /** Throws a drawing away; false when there is none. */
    fun cancel(player: UUID): Boolean {
        val draft = drawings.remove(player) ?: return false
        hub.ended(player, draft)
        return true
    }

    fun left(player: UUID) {
        drawings.remove(player)
    }

    private fun open(
        player: UUID,
        draft: Draft,
    ) {
        cancel(player)
        drawings[player] = draft
        hub.drafts(player, draft)
    }

    private fun show(
        connection: C,
        draft: Draft,
        stroke: Stroke.Changed,
    ) {
        val kind = draft.surface?.kind
        if (kind != null && stroke.added.isNotEmpty()) {
            blocks.draw(connection, PortalSurface(kind, draft.drawing.world, stroke.added))
        }
        if (stroke.removed.isNotEmpty()) blocks.restore(connection, draft.drawing.world, stroke.removed)
    }

    private companion object {
        /** A held button clicks every 4 ticks; a hand is slower. */
        val HELD: Duration = Duration.ofMillis(300)
        val ARRIVES: Duration = Duration.ofSeconds(3)
    }
}
