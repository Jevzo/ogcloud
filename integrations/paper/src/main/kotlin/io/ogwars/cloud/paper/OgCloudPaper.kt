package io.ogwars.cloud.paper

import io.ogwars.cloud.bukkit.BackendNode
import io.ogwars.cloud.bukkit.ModernNpcPackets
import io.ogwars.cloud.bukkit.TickSampler
import io.ogwars.cloud.bukkit.enableOrStop
import org.bukkit.plugin.java.JavaPlugin

/**
 * OgCloud's plugin for Paper and Folia; everything it shares with PandaSpigot lives in the bukkit module (D-0138).
 * On Folia, which has no main thread, ticks take a path of their own (D-0135).
 */
class OgCloudPaper : JavaPlugin() {
    private var node: BackendNode? = null

    override fun onEnable() =
        enableOrStop(server, logger) {
            // Kept before starting, so onDisable closes it even when starting fails.
            val started =
                BackendNode(
                    this,
                    PaperLine(this, runningFolia()),
                    ModernNpcPackets(),
                    PaperPortalBlocks(this),
                    packetTeams(runningFolia()),
                    pluginMeta.version,
                    ticks = if (runningFolia()) RegionTicks() else TickSampler(),
                ).also { node = it }
            server.maxPlayers = started.identity.maxPlayers
            started.listen(HiddenHats(started.runtime.visibility))
            started.start(PaperChat(started.runtime), PortalEffects(started.portals), PaperHiding(started.runtime))
        }

    override fun onDisable() {
        node?.close()
        node = null
    }
}

/** Folia's region threading, told apart from Paper by its scheduler class. */
internal fun runningFolia(): Boolean = runCatching { Class.forName(FOLIA_SERVER) }.isSuccess

private const val FOLIA_SERVER = "io.papermc.paper.threadedregions.RegionizedServer"
