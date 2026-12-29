package io.ogwars.cloud.paper

import io.ogwars.cloud.node.core.runtime.ServerRuntime
import io.ogwars.cloud.node.core.visibility.Visibility
import com.destroystokyo.paper.event.player.PlayerPickupExperienceEvent
import com.github.retrooper.packetevents.event.PacketListener
import com.github.retrooper.packetevents.event.PacketSendEvent
import com.github.retrooper.packetevents.protocol.packettype.PacketType
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate.Action
import io.papermc.paper.event.player.PlayerServerFullCheckEvent
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockReceiveGameEvent
import org.bukkit.event.player.PlayerAdvancementDoneEvent
import java.util.EnumSet

/** What only the current line has that would tell of a hidden moderator, or turn them away (D-0363). */
internal class PaperHiding(
    private val runtime: ServerRuntime,
) : Listener {
    /** They take no place, so a full server takes them, and somebody else in what would have been theirs. */
    @EventHandler(priority = EventPriority.HIGHEST)
    fun onFull(event: PlayerServerFullCheckEvent) {
        val player = event.playerProfile.id ?: return
        if (!event.isAllowed && runtime.admitsPastLimit(player)) event.allow(true)
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onAdvancement(event: PlayerAdvancementDoneEvent) {
        if (runtime.visibility.isHidden(event.player.uniqueId)) event.message(null)
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onOrb(event: PlayerPickupExperienceEvent) {
        if (runtime.visibility.isHidden(event.player.uniqueId)) event.isCancelled = true
    }

    /** Sculk sensors hear steps. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onVibration(event: BlockReceiveGameEvent) {
        val source = event.entity as? Player ?: return
        if (runtime.visibility.isHidden(source.uniqueId)) event.isCancelled = true
    }
}

/** Paper names whoever puts on or takes off their skin's hat to everybody, hidden or not. */
internal class HiddenHats(
    private val visibility: Visibility,
) : PacketListener {
    override fun onPacketSend(event: PacketSendEvent) {
        if (event.packetType != PacketType.Play.Server.PLAYER_INFO_UPDATE) return
        val viewer = event.user.uuid ?: return
        val info = WrapperPlayServerPlayerInfoUpdate(event)
        if (info.actions != HAT) return
        if (info.entries.any { !visibility.sees(viewer, it.profileId) }) event.isCancelled = true
    }

    private companion object {
        val HAT: EnumSet<Action> = EnumSet.of(Action.UPDATE_HAT)
    }
}
