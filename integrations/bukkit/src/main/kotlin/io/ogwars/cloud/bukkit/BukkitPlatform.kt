package io.ogwars.cloud.bukkit

import io.ogwars.cloud.contracts.events.v1.NetworkSettingsUpdated
import io.ogwars.cloud.node.core.format.TeamTablist
import io.ogwars.cloud.node.core.runtime.OnlinePlayer
import io.ogwars.cloud.node.core.runtime.ServerPlatform
import io.ogwars.cloud.node.core.runtime.ServerWorld
import io.ogwars.cloud.node.core.visibility.Sight
import io.ogwars.cloud.npc.NpcHub
import io.ogwars.cloud.portal.PortalHub
import io.ogwars.cloud.text.RichText
import org.bukkit.Location
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.entity.Player
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** node-core's view of a Paper, Folia or PandaSpigot server; [line] decides where game work runs. */
class BukkitPlatform(
    private val server: Server,
    private val serverId: String,
    private val tablist: TeamTablist<Player>,
    private val npcs: NpcHub<*>,
    private val portals: PortalHub<*>,
    private val sight: Sight<Player>,
    private val line: BukkitLine,
    private val ticks: TickSource,
) : ServerPlatform {
    override fun onlinePlayers(): List<OnlinePlayer> =
        server.onlinePlayers.map {
            OnlinePlayer(it.uniqueId, it.name, serverId)
        }

    override fun takesPlayers() = ticks.started

    override fun sample() = ticks.sample()

    override fun hasPermission(
        player: UUID,
        node: String,
    ): Boolean = server.getPlayer(player)?.hasPermission(node) ?: false

    override fun message(
        player: UUID,
        text: RichText,
    ): Boolean {
        val online = server.getPlayer(player) ?: return false
        line.send(online, text)
        return true
    }

    override fun runConsoleCommand(command: String): CompletableFuture<Boolean> {
        val known = CompletableFuture<Boolean>()
        line.global {
            runCatching {
                server.dispatchCommand(server.consoleSender, command)
            }.onSuccess { known.complete(it) }
                .onFailure { known.completeExceptionally(it) }
        }
        return known
    }

    override fun ranksChanged(players: Set<UUID>) {
        players.mapNotNull(server::getPlayer).forEach { player ->
            line.player(player) {
                // On 1.8 the task may run once they are gone, and a hidden one would stay hidden there for good.
                if (!player.isOnline) return@player
                sight.refresh(player)
                tablist.refresh(player)
                player.recalculatePermissions()
                line.refreshCommands(player)
            }
        }
    }

    override fun onServerThread(task: () -> Unit) = line.global(task)

    override fun worlds(): List<ServerWorld> = server.worlds.map(::BukkitWorld)

    override fun writeWorlds() = line.writeWorlds(server)

    /** In the very same place, which is never inside a wall. */
    override fun bringBeside(
        player: UUID,
        target: UUID,
    ): CompletableFuture<Boolean> {
        val moderator = server.getPlayer(player)
        val reported = server.getPlayer(target)
        if (moderator == null || reported == null) return CompletableFuture.completedFuture(false)
        val there = CompletableFuture<Location>()
        // Other plugins put whoever joins somewhere too.
        line.afterwards(reported) { there.complete(reported.location) }
        return there.thenCompose { line.teleport(moderator, it) }.completeOnTimeout(false, PATIENCE, TimeUnit.SECONDS)
    }

    override fun npcsChanged() = npcs.refresh()

    override fun portalsChanged() = portals.refresh()

    override fun settingsChanged(settings: NetworkSettingsUpdated) =
        line.global {
            tablist.enable(settings.tablistEnabled)
        }

    private companion object {
        /** For a player who leaves in this very moment, whose tasks no longer run. */
        const val PATIENCE = 10L
    }
}

/** On 1.8 the regular autosave ignores [autoSave]; only chunks that are unloaded wait for it. */
internal data class BukkitWorld(
    private val world: World,
) : ServerWorld {
    override var autoSave: Boolean
        get() = world.isAutoSave
        set(value) {
            world.isAutoSave = value
        }
}
