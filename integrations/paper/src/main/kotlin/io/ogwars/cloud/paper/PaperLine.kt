package io.ogwars.cloud.paper

import io.ogwars.cloud.bukkit.BukkitLine
import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.text.toComponent
import org.bukkit.Location
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import java.util.concurrent.CompletableFuture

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
    ): CompletableFuture<Boolean> = player.teleportAsync(to)

    /**
     * Under this plugin's name, so a game that shows everybody to everybody shows no hidden moderator. Folia lets it
     * be called from the region of either of the two, and waiting for the other's would show somebody who joins.
     */
    override fun draw(
        viewer: Player,
        player: Player,
        seen: Boolean,
    ) = if (seen) viewer.showPlayer(plugin, player) else viewer.hidePlayer(plugin, player)

    override fun conceal(
        player: Player,
        hidden: Boolean,
    ) {
        player.isCollidable = !hidden
        player.isSleepingIgnored = hidden
    }

    override fun watchPlayers(task: (Player) -> Unit) {
        val everyone = { plugin.server.onlinePlayers.forEach { player(it) { task(it) } } }
        plugin.server.globalRegionScheduler.runAtFixedRate(plugin, {
            everyone()
        }, BukkitLine.WATCH_TICKS, BukkitLine.WATCH_TICKS)
    }

    override fun everySecond(task: Runnable) {
        if (folia) return
        plugin.server.globalRegionScheduler.runAtFixedRate(plugin, { task.run() }, SECOND_TICKS, SECOND_TICKS)
    }

    /** The API writes no level.dat and none of what all worlds share, such as game rules; Minecraft's own command does. */
    override fun writeWorlds(server: Server) {
        when {
            // Each region saves only its own chunks, and Folia has no command to save them all.
            folia -> Unit

            server.worlds.all(World::isAutoSave) -> server.dispatchCommand(server.createCommandSender {}, SAVE_ALL)

            else -> super.writeWorlds(server)
        }
    }

    override fun refreshCommands(player: Player) = player.updateCommands()

    override fun send(
        to: CommandSender,
        text: RichText,
    ) = to.sendMessage(text.toComponent())

    private companion object {
        const val SECOND_TICKS = 20L
        const val SAVE_ALL = "minecraft:save-all"
    }
}
