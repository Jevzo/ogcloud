package io.ogwars.cloud.bukkit

import io.ogwars.cloud.npc.NpcHub
import com.github.retrooper.packetevents.event.PacketListener
import com.github.retrooper.packetevents.event.PacketSendEvent
import com.github.retrooper.packetevents.protocol.packettype.PacketType

/** The respawn packet, also sent on a change of world, makes a client drop every entity, so its NPCs follow it. */
class NpcRespawns(
    private val hub: NpcHub<*>,
) : PacketListener {
    override fun onPacketSend(event: PacketSendEvent) {
        if (event.packetType != PacketType.Play.Server.RESPAWN) return
        val player = event.user.uuid ?: return
        event.tasksAfterSend.add { hub.reset(player) }
    }
}
