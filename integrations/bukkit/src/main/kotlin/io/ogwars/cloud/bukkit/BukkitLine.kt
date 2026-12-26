package io.ogwars.cloud.bukkit

import io.ogwars.cloud.text.RichText
import org.bukkit.Location
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player

/** What differs between the Paper line and 1.8 (PandaSpigot) for the shared backend code (D-0138). */
interface BukkitLine {
    /** Work that touches the whole server, e.g. console commands and the rank tablist. */
    fun global(task: Runnable)

    /** Work on one player. */
    fun player(
        player: Player,
        task: Runnable,
    )

    fun teleport(
        player: Player,
        to: Location,
    )

    /**
     * Hands every player to [task] every [WATCH_TICKS]: no server reports the moves of someone who rides, and Folia
     * neither teleports nor respawns.
     */
    fun watchPlayers(task: (Player) -> Unit)

    /** Runs [task] every second on the main thread, on a server where rank teams and a game's own can meet (Paper). */
    fun everySecond(task: Runnable) = Unit

    /** Writes the players out, and the worlds but for those whose saving somebody turned off. */
    fun writeWorlds(server: Server) {
        server.savePlayers()
        server.worlds.filter(World::isAutoSave).forEach(World::save)
    }

    /** Sends a player's command tree again after their permissions changed; 1.8 clients have none. */
    fun refreshCommands(player: Player) = Unit

    /** Sends text to a player or the console: components on the Paper line, nearest-colour legacy text on 1.8 (D-0204). */
    fun send(
        to: CommandSender,
        text: RichText,
    )

    companion object {
        /** A quarter of a second: soon enough for NPCs to be there after a teleport. */
        const val WATCH_TICKS = 5L
    }
}
