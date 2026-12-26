package io.ogwars.cloud.paper

import io.ogwars.cloud.bukkit.BukkitLine
import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.text.toComponent
import org.bukkit.Location
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin

/** Paper: region-aware schedulers and async teleports, never the Bukkit scheduler, so Folia works too (D-0135). */
internal class PaperLine(
    private val plugin: Plugin,
    private val folia: Boolean,
) : BukkitLine {
    override fun global(task: Runnable) = plugin.server.globalRegionScheduler.execute(plugin, task)

    override fun player(
        player: Player,
        task: Runnable,
    ) {
        player.scheduler.run(plugin, { task.run() }, null)
    }

    override fun teleport(
        player: Player,
        to: Location,
    ) {
        player.teleportAsync(to)
    }

    override fun watchPlayers(task: (Player) -> Unit) {
        if (!folia) return
        val everyone = { plugin.server.onlinePlayers.forEach { player(it) { task(it) } } }
        plugin.server.globalRegionScheduler.runAtFixedRate(plugin, { everyone() }, WATCH_TICKS, WATCH_TICKS)
    }

    override fun everySecond(task: Runnable) {
        if (folia) return
        plugin.server.globalRegionScheduler.runAtFixedRate(plugin, { task.run() }, SECOND_TICKS, SECOND_TICKS)
    }

    override fun refreshCommands(player: Player) = player.updateCommands()

    override fun send(
        to: CommandSender,
        text: RichText,
    ) = to.sendMessage(text.toComponent())

    private companion object {
        // A quarter of a second: soon enough for NPCs to be there after a teleport.
        const val WATCH_TICKS = 5L
        const val SECOND_TICKS = 20L
    }
}
