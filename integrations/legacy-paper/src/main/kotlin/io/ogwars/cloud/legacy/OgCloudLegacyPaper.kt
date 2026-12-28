package io.ogwars.cloud.legacy

import io.ogwars.cloud.bukkit.BackendNode
import io.ogwars.cloud.bukkit.LegacyNpcPackets
import io.ogwars.cloud.bukkit.enableOrStop
import org.bukkit.plugin.java.JavaPlugin

/** OgCloud's PandaSpigot 1.8.8 plugin; everything it shares with Paper lives in the bukkit module (D-0138). */
class OgCloudLegacyPaper : JavaPlugin() {
    private var node: BackendNode? = null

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
            started.start(
                LegacyChat(started.runtime),
                LegacyPortalEffects(started.portals),
                PlayerLimit(server, started.identity.maxPlayers, started.runtime.messages),
            )
        }

    override fun onDisable() {
        node?.close()
        node = null
    }
}
