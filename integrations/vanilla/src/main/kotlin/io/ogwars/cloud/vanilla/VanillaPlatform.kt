package io.ogwars.cloud.vanilla

import io.ogwars.cloud.contracts.events.v1.NetworkSettingsUpdated
import io.ogwars.cloud.contracts.events.v1.NpcUpdated
import io.ogwars.cloud.node.core.format.TeamTablist
import io.ogwars.cloud.node.core.runtime.HeartbeatSample
import io.ogwars.cloud.node.core.runtime.OnlinePlayer
import io.ogwars.cloud.node.core.runtime.ServerPlatform
import io.ogwars.cloud.node.core.runtime.TickWindow
import io.ogwars.cloud.npc.NpcHub
import io.ogwars.cloud.text.RichText
import net.minecraft.commands.Commands
import net.minecraft.server.MinecraftServer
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
    private val ticks: TickWindow,
    private val permitted: (ServerPlayer, String) -> Boolean,
    private val warn: (String, Throwable?) -> Unit,
) : ServerPlatform {
    override fun onlinePlayers(): List<OnlinePlayer> =
        players.online().map { OnlinePlayer(it.uuid, players.name(it), serverId) }

    override fun sample(): HeartbeatSample {
        val memory = Runtime.getRuntime()
        return HeartbeatSample(
            players.count,
            ticks.tps(),
            ticks.mspt(),
            memory.totalMemory() - memory.freeMemory(),
            memory.maxMemory(),
        )
    }

    override fun hasPermission(
        player: UUID,
        node: String,
    ): Boolean = players[player]?.let { permitted(it, node) } ?: false

    override fun message(
        player: UUID,
        text: RichText,
    ): Boolean {
        val online = players[player] ?: return false
        server.execute { online.sendSystemMessage(text.toMinecraft()) }
        return true
    }

    /** Completes with whether a command of that name exists, as Bukkit's dispatch tells. */
    override fun runConsoleCommand(command: String): CompletableFuture<Boolean> {
        val known = CompletableFuture<Boolean>()
        server.execute {
            runCatching {
                val line = Commands.trimOptionalPrefix(command)
                val parsed = server.commands.dispatcher.parse(line, server.createCommandSourceStack())
                server.commands.performCommand(parsed, line)
                parsed.context.nodes.isNotEmpty()
            }.onSuccess { known.complete(it) }
                .onFailure { known.completeExceptionally(it) }
        }
        return known
    }

    override fun ranksChanged(players: Set<UUID>) {
        players.mapNotNull { this.players[it] }.forEach { player ->
            server.execute {
                tablist.refresh(player)
                // The command tree a client sees follows its permissions.
                server.commands.sendCommands(player)
            }
        }
    }

    /** Any change to the group's NPCs reloads them from the read model (D-0104). */
    override fun npcChanged(update: NpcUpdated) = reloadNpcs()

    override fun welcomed() = reloadNpcs()

    private fun reloadNpcs() {
        npcs.reload().whenComplete { _, error ->
            // The next NPC change or Welcome loads them again.
            if (error != null) warn("Could not load the group's NPCs", error)
        }
    }

    override fun settingsChanged(settings: NetworkSettingsUpdated) =
        server.execute {
            tablist.enable(settings.tablistEnabled)
        }
}
