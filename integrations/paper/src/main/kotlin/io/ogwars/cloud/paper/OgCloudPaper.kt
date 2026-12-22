package io.ogwars.cloud.paper

import io.ogwars.cloud.bukkit.BackendNode
import io.ogwars.cloud.bukkit.ModernNpcPackets
import io.ogwars.cloud.bukkit.ScoreboardBoards
import io.ogwars.cloud.bukkit.TickSampler
import io.ogwars.cloud.bukkit.enableOrStop
import org.bukkit.plugin.java.JavaPlugin

/**
 * OgCloud's plugin for Paper and Folia; everything it shares with PandaSpigot lives in the bukkit module (D-0138).
 * On Folia, which has no main thread and no scoreboards, ticks and tablist teams take Folia's own paths (D-0135).
 */
class OgCloudPaper : JavaPlugin() {
    private var node: BackendNode? = null

    override fun onEnable() =
        enableOrStop(server, logger) {
            val line = PaperLine(this)
            val folia = runningFolia()
            // Kept before starting, so onDisable closes it even when starting fails.
            val started =
                BackendNode(
                    this,
                    line,
                    ModernNpcPackets(),
                    pluginMeta.version,
                    ticks = if (folia) RegionTicks() else TickSampler(),
                    boards = if (folia) foliaTeams() else ScoreboardBoards(server, line),
                ).also { node = it }
            server.maxPlayers = started.identity.maxPlayers
            started.start(PaperChat(started.runtime))
        }

    override fun onDisable() {
        node?.close()
        node = null
    }
}

/** Folia's region threading, told apart from Paper by its scheduler class. */
internal fun runningFolia(): Boolean = runCatching { Class.forName(FOLIA_SERVER) }.isSuccess

private const val FOLIA_SERVER = "io.papermc.paper.threadedregions.RegionizedServer"
