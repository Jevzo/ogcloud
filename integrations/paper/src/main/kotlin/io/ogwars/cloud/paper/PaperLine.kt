package io.ogwars.cloud.paper

import io.ogwars.cloud.bukkit.BukkitLine
import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.text.toComponent
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.attribute.Attribute
import org.bukkit.attribute.AttributeModifier
import org.bukkit.command.CommandSender
import org.bukkit.entity.Mob
import org.bukkit.entity.Player
import org.bukkit.inventory.EquipmentSlotGroup
import org.bukkit.plugin.Plugin
import java.util.concurrent.CompletableFuture

/** Paper: region-aware schedulers and async teleports, never the Bukkit scheduler, so Folia works too (D-0135). */
internal class PaperLine(
    private val plugin: Plugin,
    private val folia: Boolean,
) : BukkitLine {
    /** What Minecraft itself does to the dot of a player who sneaks; nothing of it is saved with them. */
    private val noDot =
        AttributeModifier(
            NamespacedKey(plugin, "hidden"),
            -1.0,
            AttributeModifier.Operation.MULTIPLY_SCALAR_1,
            EquipmentSlotGroup.ANY,
        )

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
        // Who joins hears of the locator bar's dots before any plugin can hide somebody from them.
        player.getAttribute(Attribute.WAYPOINT_TRANSMIT_RANGE)?.run {
            removeModifier(noDot)
            if (hidden) addTransientModifier(noDot)
        }
        if (hidden) shakeOff(player)
    }

    /** Whatever hunts them already is asked no more. Folia answers only for chunks that this very region holds. */
    private fun shakeOff(player: Player) {
        if (!plugin.server.isOwnedByCurrentRegion(player.location, HUNT_CHUNKS)) return
        player
            .getNearbyEntities(BukkitLine.HUNT, BukkitLine.HUNT, BukkitLine.HUNT)
            .filterIsInstance<Mob>()
            .filter { it.target == player }
            .forEach { it.target = null }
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
        const val HUNT_CHUNKS = 3
        const val SAVE_ALL = "minecraft:save-all"
    }
}
