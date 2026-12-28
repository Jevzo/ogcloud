package io.ogwars.cloud.legacy

import io.ogwars.cloud.bukkit.BackendNode
import io.ogwars.cloud.bukkit.LegacyNpcPackets
import io.ogwars.cloud.bukkit.enableOrStop
import com.github.retrooper.packetevents.PacketEvents
import com.github.retrooper.packetevents.event.PacketListenerCommon
import com.github.retrooper.packetevents.event.PacketListenerPriority
import org.bukkit.entity.Player
import org.bukkit.plugin.java.JavaPlugin

/** OgCloud's PandaSpigot 1.8.8 plugin; everything it shares with Paper lives in the bukkit module (D-0138). */
class OgCloudLegacyPaper : JavaPlugin() {
    private var node: BackendNode? = null
    private var hiding: PacketListenerCommon? = null

    override fun onEnable() =
        enableOrStop(server, logger) {
            val line = LegacyLine(this)
            // Kept before starting, so onDisable closes it even when starting fails.
            val started =
                BackendNode(
                    this,
                    line,
                    LegacyNpcPackets(),
                    LegacyPortalBlocks(line),
                    ScoreboardTeams(server),
                    description.version,
                ).also { node = it }
            hiding =
                PacketEvents.getAPI().eventManager.registerListener(
                    HiddenPackets(server, started.runtime.visibility),
                    PacketListenerPriority.NORMAL,
                )
            started.start(
                LegacyChat(started.runtime),
                LegacyPortalEffects(started.portals),
                PlayerLimit(server, started.runtime),
                HiddenAchievements(started.runtime.visibility),
            )
            // 1.8 does not keep plugins apart: a game that shows everybody shows whom OgCloud hides.
            server.scheduler.runTaskTimer(this, { started.sight.repair(Player::canSee) }, SECOND_TICKS, SECOND_TICKS)
        }

    override fun onDisable() {
        hiding?.let { PacketEvents.getAPI().eventManager.unregisterListener(it) }
        node?.close()
        node = null
    }

    private companion object {
        const val SECOND_TICKS = 20L
    }
}
