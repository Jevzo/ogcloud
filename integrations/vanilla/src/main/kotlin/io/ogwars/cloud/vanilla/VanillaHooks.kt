package io.ogwars.cloud.vanilla

import io.ogwars.cloud.vanilla.forwarding.HandshakeGate
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.Packet
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.InteractionHand
import net.minecraft.world.level.Level
import java.util.UUID

/** What the mixins call into: everything OgCloud does on Minecraft's own classes, whichever loader runs them. */
interface VanillaHooks {
    val gate: HandshakeGate

    /** The group's players per server (D-0134). */
    val maxPlayers: Int

    fun tickStarted()

    fun tickEnded()

    fun joined(player: ServerPlayer)

    /** The player respawned as a new player object, with a client that dropped every entity. */
    fun respawned(player: ServerPlayer)

    /** Something put the player elsewhere, so they did not walk there. */
    fun teleported(player: ServerPlayer)

    fun left(player: ServerPlayer)

    /** A click on an entity, which may be an NPC the world does not know (D-0267). */
    fun npcClicked(
        player: ServerPlayer,
        entityId: Int,
        rightClick: Boolean,
    )

    /** A right click with what is in [hand]; true when it painted a portal, so nothing else may come of it (D-0361). */
    fun used(
        player: ServerPlayer,
        hand: InteractionHand,
    ): Boolean

    /** A left click on a block; true when it took a portal's block out. */
    fun struck(player: ServerPlayer): Boolean

    /** A swing of the arm, which alone tells of a left click in the air. */
    fun swung(player: ServerPlayer)

    /** Whether the portal block [at] belongs to one of OgCloud's portals, so it does nothing by itself. */
    fun movesPlayers(
        level: Level,
        at: BlockPos,
    ): Boolean

    /**
     * Whether what the player says goes on to the others; one who is muted (D-0364), or says what a chat rule holds back
     * (D-0366), reads why not. Asked once for each message.
     */
    fun mayBroadcast(
        player: ServerPlayer,
        text: String,
    ): Boolean

    /** The same for a [command], without its slash, that may be one for talking. */
    fun mayRun(
        player: ServerPlayer,
        command: String,
    ): Boolean

    /** The same for what they write on a sign, in a book or on an item, each of [parts] by itself. */
    fun mayWrite(
        player: ServerPlayer,
        parts: List<String>,
    ): Boolean

    /** What to run in place of a whisper to somebody the player cannot see (D-0363); null for the command as it is. */
    fun toNobody(
        player: ServerPlayer,
        command: String,
    ): String?

    /** Whether the player hides from everybody but the team (D-0363). */
    fun hides(player: ServerPlayer): Boolean

    /** Whether [viewer] may know that [player] is here; the console, null, knows of everybody. */
    fun sees(
        viewer: ServerPlayer?,
        player: ServerPlayer,
    ): Boolean

    /** Whether the player may come although the server is full. */
    fun admitsPastLimit(player: UUID): Boolean

    /** Whether what the server tells everybody, such as who joined or died, names nobody who hides. */
    fun mayTell(message: Component): Boolean

    /** [packet] without whom [viewer] may not see in the tablist; an empty one needs no sending. */
    fun withoutHidden(
        viewer: ServerPlayer,
        packet: Packet<*>,
    ): Packet<*>

    /** Shows a player's chat line in their rank's format; false leaves it to vanilla. */
    fun chat(
        player: ServerPlayer,
        message: Component,
    ): Boolean
}
