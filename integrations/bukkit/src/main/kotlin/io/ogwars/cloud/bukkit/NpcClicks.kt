package io.ogwars.cloud.bukkit

import io.ogwars.cloud.npc.NpcHub
import com.github.retrooper.packetevents.event.PacketListener
import com.github.retrooper.packetevents.event.PacketReceiveEvent
import com.github.retrooper.packetevents.manager.server.ServerVersion
import com.github.retrooper.packetevents.protocol.packettype.PacketType
import com.github.retrooper.packetevents.protocol.player.InteractionHand
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientAttack
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity.InteractAction

/**
 * Hands clicks on fake entities to the hub, each once: attacks are left clicks, the main hand's interactions right
 * clicks.
 */
class NpcClicks(
    private val hub: NpcHub<*>,
) : PacketListener {
    override fun onPacketReceive(event: PacketReceiveEvent) {
        val player = event.user.uuid ?: return
        when (event.packetType) {
            // From 26.1 on; before, an attack is one kind of interaction.
            PacketType.Play.Client.ATTACK -> {
                hub.clicked(player, WrapperPlayClientAttack(event).entityId, rightClick = false)
            }

            PacketType.Play.Client.INTERACT_ENTITY -> {
                val packet = WrapperPlayClientInteractEntity(event)
                when {
                    packet.action == InteractAction.ATTACK -> {
                        hub.clicked(player, packet.entityId, rightClick = false)
                    }

                    packet.action == rightClickOn(event.serverVersion) && packet.hand == InteractionHand.MAIN_HAND -> {
                        hub.clicked(player, packet.entityId, rightClick = true)
                    }
                }
            }
        }
    }

    /** Until 26.1 a right click is two packets, "at" a point and a plain one; since then it is the one "at" a point. */
    private fun rightClickOn(server: ServerVersion) =
        if (server.isNewerThanOrEquals(ServerVersion.V_26_1)) InteractAction.INTERACT_AT else InteractAction.INTERACT
}
