package io.ogwars.cloud.velocity

import io.ogwars.cloud.node.core.runtime.HeartbeatSample
import io.ogwars.cloud.node.core.runtime.OnlinePlayer
import io.ogwars.cloud.node.core.runtime.ProxyPlatform
import io.ogwars.cloud.node.core.state.Backend
import io.ogwars.cloud.node.core.text.ChatAction
import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.text.toComponent
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ProxyServer
import com.velocitypowered.api.proxy.server.ServerInfo
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.CompletableFuture

/**
 * node-core's view of Velocity. Backends register under their server id, so a player's current server name is the
 * id itself and group ids may contain dashes (v1 bug 2).
 */
internal class VelocityPlatform(
    private val proxy: ProxyServer,
    private val via: ViaProtocols?,
) : ProxyPlatform {
    override fun onlinePlayers(): List<OnlinePlayer> = proxy.allPlayers.map { it.asOnline() }

    // Velocity has no tick loop, so there is no tick rate to report.
    override fun sample() = HeartbeatSample.now(proxy.playerCount)

    override fun hasPermission(
        player: UUID,
        node: String,
    ): Boolean = proxy.getPlayer(player).map { it.hasPermission(node) }.orElse(false)

    override fun message(
        player: UUID,
        text: RichText,
    ): Boolean = message(player, text, emptyList())

    override fun message(
        player: UUID,
        text: RichText,
        actions: List<ChatAction>,
    ): Boolean {
        val online = proxy.getPlayer(player).orElse(null) ?: return false
        online.sendMessage(text.toComponent(actions))
        return true
    }

    override fun runConsoleCommand(command: String): CompletableFuture<Boolean> =
        proxy.commandManager.executeAsync(proxy.consoleCommandSource, command)

    override fun registered(backend: Backend) {
        // A new address replaces the old registration; players on it keep their connection.
        proxy.getServer(backend.id).ifPresent { proxy.unregisterServer(it.serverInfo) }
        proxy.registerServer(ServerInfo(backend.id, InetSocketAddress(backend.host, backend.port)))
        via?.register(backend.id, backend.protocol)
    }

    override fun unregistered(backend: Backend) {
        proxy.getServer(backend.id).ifPresent { proxy.unregisterServer(it.serverInfo) }
    }

    override fun connect(
        player: UUID,
        backend: Backend,
    ): CompletableFuture<Boolean> {
        val online = proxy.getPlayer(player).orElse(null)
        val server = proxy.getServer(backend.id).orElse(null)
        if (online == null || server == null) return CompletableFuture.completedFuture(false)
        return online.createConnectionRequest(server).connectWithIndication()
    }

    override fun kick(
        player: UUID,
        text: RichText,
    ) {
        proxy.getPlayer(player).ifPresent { it.disconnect(text.toComponent()) }
    }
}

internal fun Player.asOnline() = OnlinePlayer(uniqueId, username, currentServer.map { it.serverInfo.name }.orElse(null))

/** The text followed by its [actions], each of which can be clicked. */
internal fun RichText.toComponent(actions: List<ChatAction>): Component =
    actions.fold(toComponent()) { line, action ->
        val click =
            if (action.runs) ClickEvent.runCommand(action.command) else ClickEvent.suggestCommand(action.command)
        line.append(action.text.toComponent().clickEvent(click))
    }
