package io.ogwars.cloud.vanilla

import io.ogwars.cloud.vanilla.forwarding.HandshakeGate
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer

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

    fun left(player: ServerPlayer)

    /** A click on an entity, which may be an NPC the world does not know (D-0267). */
    fun npcClicked(
        player: ServerPlayer,
        entityId: Int,
        rightClick: Boolean,
    )

    /** Shows a player's chat line in their rank's format; false leaves it to vanilla. */
    fun chat(
        player: ServerPlayer,
        message: Component,
    ): Boolean
}
