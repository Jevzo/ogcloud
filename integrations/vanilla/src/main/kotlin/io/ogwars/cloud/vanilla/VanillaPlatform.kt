package io.ogwars.cloud.vanilla

import io.ogwars.cloud.contracts.events.v1.NetworkSettingsUpdated
import io.ogwars.cloud.node.core.format.TeamTablist
import io.ogwars.cloud.node.core.runtime.HeartbeatSample
import io.ogwars.cloud.node.core.runtime.OnlinePlayer
import io.ogwars.cloud.node.core.runtime.ServerPlatform
import io.ogwars.cloud.node.core.runtime.ServerWorld
import io.ogwars.cloud.node.core.runtime.TickWindow
import io.ogwars.cloud.node.core.visibility.Sight
import io.ogwars.cloud.npc.NpcHub
import io.ogwars.cloud.portal.PortalHub
import io.ogwars.cloud.text.RichText
import net.minecraft.commands.Commands
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import java.util.UUID
import java.util.concurrent.CompletableFuture

/** node-core's view of a Fabric or NeoForge server; game work runs on the server thread. */
class VanillaPlatform(
    private val server: MinecraftServer,
    private val serverId: String,
    private val players: OnlinePlayers,
    private val tablist: TeamTablist<ServerPlayer>,
    private val npcs: NpcHub<*>,
    private val portals: PortalHub<*>,
    private val sight: Sight<ServerPlayer>,
    private val places: VanillaPlaces,
    private val ticks: TickWindow,
    private val permitted: (ServerPlayer, String) -> Boolean,
) : ServerPlatform {
    override fun onlinePlayers(): List<OnlinePlayer> =
        players.online().map { OnlinePlayer(it.uuid, players.name(it), serverId) }

    override fun takesPlayers() = ticks.started

    override fun sample() = HeartbeatSample.now(ticks.tps(), ticks.mspt())

    override fun hasPermission(
        player: UUID,
        node: String,
    ): Boolean = players[player]?.let { permitted(it, node) } ?: false

    override fun message(
        player: UUID,
        text: RichText,
    ): Boolean {
        val online = players[player] ?: return false
        server.onItsThread { online.sendSystemMessage(text.toMinecraft()) }
        return true
    }

    /** Completes with whether a command of that name exists, as Bukkit's dispatch tells. */
    override fun runConsoleCommand(command: String): CompletableFuture<Boolean> {
        val known = CompletableFuture<Boolean>()
        server.onItsThread {
            known.completeWith {
                val line = Commands.trimOptionalPrefix(command)
                val parsed = server.commands.dispatcher.parse(line, server.createCommandSourceStack())
                server.commands.performCommand(parsed, line)
                parsed.context.nodes.isNotEmpty()
            }
        }
        return known
    }

    override fun bringBeside(
        player: UUID,
        target: UUID,
    ): CompletableFuture<Boolean> {
        val done = CompletableFuture<Boolean>()
        server.onItsThread {
            done.completeWith { places.position(target)?.let { places.teleport(player, it) } ?: false }
        }
        return done
    }

    override fun ranksChanged(players: Set<UUID>) {
        players.mapNotNull { this.players[it] }.forEach { player ->
            server.onItsThread {
                sight.refresh(player)
                tablist.refresh(player)
                // The command tree a client sees follows its permissions.
                server.commands.sendCommands(player)
            }
        }
    }

    override fun onServerThread(task: () -> Unit) = server.onItsThread(task)

    override fun worlds(): List<ServerWorld> = server.allLevels.map(::VanillaWorld)

    override fun writeWorlds() {
        server.saveEverything(true, false, false)
    }

    override fun npcsChanged() = npcs.refresh()

    override fun portalsChanged() = portals.refresh()

    override fun settingsChanged(settings: NetworkSettingsUpdated) =
        server.onItsThread {
            tablist.enable(settings.tablistEnabled)
        }
}

private fun <T> CompletableFuture<T>.completeWith(work: () -> T) {
    runCatching(work).onSuccess { complete(it) }.onFailure { completeExceptionally(it) }
}

private class VanillaWorld(
    private val level: ServerLevel,
) : ServerWorld {
    override var autoSave: Boolean
        get() = !level.noSave
        set(value) {
            level.noSave = !value
            // An empty server pauses and saves only once as it does, which may have been just now.
            if (value && level.server.playerCount == 0) level.server.onItsThread { level.save(null, false, false) }
        }
}

/** Runs [task] in the server's loop. Minecraft runs what comes after that on the caller's thread, so it is dropped. */
internal fun MinecraftServer.onItsThread(task: () -> Unit) = execute { if (isSameThread) task() }
