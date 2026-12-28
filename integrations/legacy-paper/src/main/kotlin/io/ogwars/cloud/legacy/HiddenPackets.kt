package io.ogwars.cloud.legacy

import io.ogwars.cloud.node.core.visibility.TablistClients
import io.ogwars.cloud.node.core.visibility.TablistClients.News
import io.ogwars.cloud.node.core.visibility.Visibility
import com.github.retrooper.packetevents.event.PacketListener
import com.github.retrooper.packetevents.event.PacketSendEvent
import com.github.retrooper.packetevents.event.UserDisconnectEvent
import com.github.retrooper.packetevents.protocol.packettype.PacketType
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfo
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnPlayer
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTabComplete
import org.bukkit.Server
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerAchievementAwardedEvent

/**
 * What 1.8 tells of a hidden player all the same (D-0363): the tablist's latencies and the entry's removal name them,
 * commands suggest them, and any plugin that shows everybody to everybody undoes OgCloud's hiding.
 */
internal class HiddenPackets(
    private val server: Server,
    private val visibility: Visibility,
    private val clients: TablistClients = TablistClients(visibility),
) : PacketListener {
    override fun onPacketSend(event: PacketSendEvent) {
        val viewer = event.user.uuid ?: return
        when (event.packetType) {
            PacketType.Play.Server.PLAYER_INFO -> {
                val info = WrapperPlayServerPlayerInfo(event)
                val news =
                    when (info.action) {
                        WrapperPlayServerPlayerInfo.Action.ADD_PLAYER -> News.ADDED
                        WrapperPlayServerPlayerInfo.Action.REMOVE_PLAYER -> News.REMOVED
                        else -> News.CHANGED
                    }
                val told =
                    info.playerDataList.filter {
                        clients.hears(event.user, viewer, it.userProfile?.uuid ?: return@filter true, news)
                    }
                if (told.isEmpty()) {
                    event.isCancelled = true
                } else if (told.size < info.playerDataList.size) {
                    info.playerDataList = told
                    event.markForReEncode(true)
                }
            }

            PacketType.Play.Server.SPAWN_PLAYER -> {
                if (!visibility.sees(viewer, WrapperPlayServerSpawnPlayer(event).uuid)) event.isCancelled = true
            }

            PacketType.Play.Server.TAB_COMPLETE -> {
                val unseen = server.onlinePlayers.filterNot { visibility.sees(viewer, it.uniqueId) }.map { it.name }
                if (unseen.isEmpty()) return
                val suggested = WrapperPlayServerTabComplete(event)
                suggested.commandMatches = suggested.commandMatches.filterNot { it.text in unseen }
                event.markForReEncode(true)
            }
        }
    }

    override fun onUserDisconnect(event: UserDisconnectEvent) = clients.gone(event.user)
}

/** 1.8 tells everybody about an achievement; whoever hides earns none meanwhile. */
internal class HiddenAchievements(
    private val visibility: Visibility,
) : Listener {
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onAchievement(event: PlayerAchievementAwardedEvent) {
        if (visibility.isHidden(event.player.uniqueId)) event.isCancelled = true
    }
}
