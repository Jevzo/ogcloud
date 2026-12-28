package io.ogwars.cloud.legacy

import io.ogwars.cloud.bukkit.BukkitLine
import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.text.toLegacy
import org.bukkit.Location
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import java.util.concurrent.CompletableFuture

/** PandaSpigot 1.8.8: one main thread, and legacy text only. */
internal class LegacyLine(
    private val plugin: Plugin,
) : BukkitLine {
    override fun global(task: Runnable) {
        if (plugin.server.isPrimaryThread) task.run() else plugin.server.scheduler.runTask(plugin, task)
    }

    override fun player(
        player: Player,
        task: Runnable,
    ) = global(task)

    override fun afterwards(
        player: Player,
        task: Runnable,
    ) {
        plugin.server.scheduler.runTask(plugin, task)
    }

    override fun teleport(
        player: Player,
        to: Location,
    ): CompletableFuture<Boolean> {
        val there = CompletableFuture<Boolean>()
        global { there.complete(player.teleport(to)) }
        return there
    }

    override fun draw(
        viewer: Player,
        player: Player,
        seen: Boolean,
    ) = if (seen) viewer.showPlayer(player) else viewer.hidePlayer(player)

    override fun conceal(
        player: Player,
        hidden: Boolean,
    ) {
        player.spigot().collidesWithEntities = !hidden
        player.isSleepingIgnored = hidden
    }

    override fun watchPlayers(task: (Player) -> Unit) {
        val everyone = Runnable { plugin.server.onlinePlayers.forEach(task) }
        plugin.server.scheduler.runTaskTimer(plugin, everyone, BukkitLine.WATCH_TICKS, BukkitLine.WATCH_TICKS)
    }

    override fun send(
        to: CommandSender,
        text: RichText,
    ) = to.sendMessage(text.toLegacy())
}
