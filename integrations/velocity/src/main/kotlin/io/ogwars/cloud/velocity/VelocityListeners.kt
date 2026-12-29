package io.ogwars.cloud.velocity

import io.ogwars.cloud.contracts.PermissionNodes
import io.ogwars.cloud.node.core.command.BackendCommand
import io.ogwars.cloud.node.core.permission.Decision
import io.ogwars.cloud.node.core.routing.Route
import io.ogwars.cloud.node.core.runtime.LoginDecision
import io.ogwars.cloud.node.core.runtime.ProxyRuntime
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.visibility.HiddenLogin
import io.ogwars.cloud.text.toComponent
import io.ogwars.cloud.text.toPlain
import com.velocitypowered.api.event.EventTask
import com.velocitypowered.api.event.ResultedEvent
import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.command.CommandExecuteEvent
import com.velocitypowered.api.event.connection.DisconnectEvent
import com.velocitypowered.api.event.connection.LoginEvent
import com.velocitypowered.api.event.connection.PostLoginEvent
import com.velocitypowered.api.event.permission.PermissionsSetupEvent
import com.velocitypowered.api.event.player.KickedFromServerEvent
import com.velocitypowered.api.event.player.PlayerChatEvent
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent
import com.velocitypowered.api.event.player.ServerConnectedEvent
import com.velocitypowered.api.event.player.ServerPostConnectEvent
import com.velocitypowered.api.event.player.ServerPreConnectEvent
import com.velocitypowered.api.permission.PermissionFunction
import com.velocitypowered.api.permission.PermissionProvider
import com.velocitypowered.api.permission.Tristate
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ProxyServer
import com.velocitypowered.api.util.GameProfile
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TranslatableComponent
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Velocity's events, handed to node-core's proxy runtime. */
internal class VelocityListeners(
    private val proxy: ProxyServer,
    private val runtime: ProxyRuntime,
) {
    // The connection that holds each player's rank and session here, from the start of its login. Velocity lets a second
    // login of a player replace the first, whose end must then not count as the player's.
    private val connections = ConcurrentHashMap<UUID, Player>()

    /** Waits for the controller's verdict (maintenance, rank) without holding a Velocity thread. */
    @Subscribe
    fun onLogin(event: LoginEvent): EventTask? {
        if (!event.result.isAllowed) return null
        val player = event.player
        connections[player.uniqueId] = player
        val login =
            runtime.login(player.uniqueId, player.username, player.remoteAddress.address) {
                player.hasPermission(PermissionNodes.MAINTENANCE_BYPASS)
            }
        val decided =
            login.thenAccept { decision ->
                if (decision is LoginDecision.Denied) {
                    event.result = ResultedEvent.ComponentResult.denied(decision.message.toComponent())
                }
                // A player who quit meanwhile is reported gone a second time, after the rank was loaded.
                connections.putIfAbsent(player.uniqueId, player)
            }
        return EventTask.resumeWhenComplete(decided)
    }

    @Subscribe
    fun onPostLogin(event: PostLoginEvent) {
        val player = event.player
        runtime.joined(player.uniqueId, player.username)
    }

    @Subscribe
    fun onChooseInitialServer(event: PlayerChooseInitialServerEvent) {
        when (val route = runtime.initialServer(event.player.uniqueId)) {
            is Route.To -> proxy.getServer(route.backend.id).ifPresent(event::setInitialServer)
            is Route.Kick -> event.player.disconnect(text(route.reason))
            Route.NoRoom -> event.player.disconnect(text(Message.KICK_NO_SERVERS))
        }
    }

    @Subscribe
    fun onServerConnected(event: ServerConnectedEvent) {
        val from = event.previousServer.map { it.serverInfo.name }.orElse(null)
        runtime.switched(event.player.uniqueId, from, event.server.serverInfo.name)
    }

    @Subscribe
    fun onServerPostConnect(event: ServerPostConnectEvent) {
        event.player.currentServer.ifPresent { runtime.arrived(event.player.uniqueId, it.serverInfo.name) }
    }

    @Subscribe
    fun onDisconnect(event: DisconnectEvent) {
        val player = event.player
        if (!connections.remove(player.uniqueId, player)) return
        // A login that was refused or given up while the player is still here on their older connection.
        val older = proxy.getPlayer(player.uniqueId).orElse(null)?.takeIf { it !== player }
        if (older != null) connections[player.uniqueId] = older else runtime.left(player.uniqueId)
    }

    /** Keeps players without the bypass out of groups in maintenance on every way in, `/server` included (D-0325). */
    @Subscribe
    fun onServerPreConnect(event: ServerPreConnectEvent) {
        val target = event.result.server.orElse(null) ?: return
        val player = event.player
        if (runtime.mayEnter(player.uniqueId, target.serverInfo.name)) return
        event.result = ServerPreConnectEvent.ServerResult.denied()
        if (player.currentServer.isPresent) {
            player.sendMessage(text(Message.SWITCH_GROUP_MAINTENANCE))
        } else {
            player.disconnect(text(Message.KICK_GROUP_MAINTENANCE))
        }
    }

    /**
     * Tells the server a player really goes to whether they hide (D-0363), in the profile that Velocity is about to
     * forward with its token. Whatever was said to the last server goes.
     */
    @Subscribe(priority = Short.MIN_VALUE)
    fun afterPreConnect(event: ServerPreConnectEvent) {
        val target = event.result.server.orElse(null) ?: return
        val player = event.player
        val marks = runtime.hiddenLogin(player.uniqueId, target.serverInfo.name)?.toProperties().orEmpty()
        val held = player.gameProfileProperties
        val told =
            held.filterNot { it.name in HiddenLogin.PROPERTIES } +
                marks.map { (name, value) -> GameProfile.Property(name, value, "") }
        if (told != held) player.gameProfileProperties = told
    }

    /**
     * A backend that kicks a player who plays on it, or refuses one who just joined, has the last word, as in v1. One
     * that went down sends its players, those still joining included, to another default-group server; a player who was
     * only switching to it stays where they are.
     */
    @Subscribe
    fun onKickedFromServer(event: KickedFromServerEvent) {
        // Paper refuses at the end of a switch, when the player has no server left to stay on.
        val stranded =
            event.player.currentServer.isEmpty && event.result is KickedFromServerEvent.DisconnectPlayer
        if (stranded && isFull(event)) return sendPastFull(event)
        if (!wentDown(event)) {
            if (stranded && runtime.isMoving(event.player.uniqueId)) sendBack(event)
            return
        }
        if (event.kickedDuringServerConnect()) {
            event.result = KickedFromServerEvent.Notify.create(text(Message.SWITCH_SERVER_DOWN))
            return
        }
        val route = runtime.failed(event.player.uniqueId, event.server.serverInfo.name)
        // Velocity still names the server that went down as the current one of a player who was on it.
        event.result =
            if (event.player.currentServer.isPresent) {
                sentOn(route, text(Message.KICK_SERVER_DOWN), Message.KICK_SERVER_DOWN)
            } else {
                sentOn(route, Component.empty(), Message.KICK_NO_SERVERS)
            }
    }

    /** To another backend of the full one's group, or else to the default group, saying why (D-0142, D-0325). */
    private fun sendPastFull(event: KickedFromServerEvent) {
        val full = event.server.serverInfo.name
        val route = runtime.refused(event.player.uniqueId, full)
        val sameGroup = route is Route.To && route.backend.groupId == runtime.directory[full]?.groupId
        val message = if (sameGroup) Component.empty() else text(Message.KICK_SERVER_FULL)
        event.result = sentOn(route, message, Message.KICK_NO_SERVERS)
    }

    /** A move that a server refused ends in the default group with the server's reason, not off the network (D-0325). */
    private fun sendBack(event: KickedFromServerEvent) {
        val route = runtime.failed(event.player.uniqueId, event.server.serverInfo.name)
        val server = (route as? Route.To)?.let { proxy.getServer(it.backend.id).orElse(null) } ?: return
        event.result =
            KickedFromServerEvent.RedirectPlayer.create(server, event.serverKickReason.orElse(Component.empty()))
    }

    // A redirect always carries a [message], if an empty one: without it Velocity tells the player it could not connect
    // them, although it just did.
    private fun sentOn(
        route: Route,
        message: Component,
        nowhere: Message,
    ): KickedFromServerEvent.ServerKickResult {
        val server = (route as? Route.To)?.let { proxy.getServer(it.backend.id).orElse(null) }
        return if (server != null) {
            KickedFromServerEvent.RedirectPlayer.create(server, message)
        } else {
            KickedFromServerEvent.DisconnectPlayer.create(text((route as? Route.Kick)?.reason ?: nowhere))
        }
    }

    // A server that breaks off, as a stopping 1.8 one does, gives no reason, or Velocity fills in its own.
    private fun wentDown(event: KickedFromServerEvent): Boolean =
        event.serverKickReason.isEmpty ||
            gives(event, CONNECTION_CLOSED) ||
            gives(event, SERVER_CLOSED, setOf(BUKKIT_CLOSED))

    // OgCloud's PandaSpigot plugin refuses with the catalog's text, since it lifts the server's own (D-0134).
    private val fullTexts by lazy {
        setOf(
            LEGACY_SERVER_FULL,
            runtime.messages.text(Message.KICK_SERVER_FULL).toPlain(),
        )
    }

    private fun isFull(event: KickedFromServerEvent): Boolean = gives(event, SERVER_FULL, fullTexts)

    /** Whether the reason is the translation [key] or, from a server that sends plain text, one of [texts]. */
    private fun gives(
        event: KickedFromServerEvent,
        key: String,
        texts: Set<String> = emptySet(),
    ): Boolean =
        when (val reason = event.serverKickReason.orElse(null)) {
            is TranslatableComponent -> reason.key() == key
            null -> false
            else -> PlainTextComponentSerializer.plainText().serialize(reason).replace(LEGACY_CODE, "") in texts
        }

    /** OgCloud decides players' permissions while its permission system is on; otherwise the previous provider does. */
    @Subscribe
    fun onPermissionsSetup(event: PermissionsSetupEvent) {
        val player = event.subject as? Player ?: return
        val previous = event.provider
        event.provider =
            PermissionProvider { subject ->
                val fallback = previous.createFunction(subject)
                PermissionFunction { node ->
                    val enabled = runtime.network.settings.permissionSystemEnabled
                    when (runtime.permissions.decide(player.uniqueId, node, enabled)) {
                        Decision.ALLOW -> Tristate.TRUE
                        Decision.DENY -> Tristate.FALSE
                        Decision.DEFAULT -> fallback.getPermissionValue(node)
                    }
                }
            }
    }

    /**
     * `/ogcloud npc` and its like belong to the backend's plugin, so the proxy passes them on (v1 bug 4). A muted player's
     * commands for talking are refused by whoever runs them, here only the proxy's own (D-0364).
     */
    @Subscribe
    fun onCommand(event: CommandExecuteEvent) {
        if (isBackendCommand(event.command)) {
            event.result = CommandExecuteEvent.CommandResult.forwardToServer()
            return
        }
        val player = event.commandSource as? Player ?: return
        val name = event.command.trimStart().substringBefore(' ')
        if (!proxy.commandManager.hasCommand(name, player)) return
        val refusal = runtime.mutes.refusal(player.uniqueId, event.command) ?: return
        event.result = CommandExecuteEvent.CommandResult.denied()
        player.sendMessage(refusal.toComponent())
    }

    /**
     * What players write and what they tell each other, for the reports of the next minutes (D-0365), read after every
     * other plugin had its say. Reading a signed message is fine, only holding it back would lose the player.
     */
    @Subscribe(priority = Short.MIN_VALUE)
    fun onChat(event: PlayerChatEvent) {
        if (!event.result.isAllowed) return
        runtime.chat.said(event.player.asOnline(), event.result.message.orElse(event.message))
    }

    @Subscribe(priority = Short.MIN_VALUE)
    fun afterCommand(event: CommandExecuteEvent) {
        val player = event.commandSource as? Player ?: return
        // One that goes on to the server is not called allowed.
        if (!event.result.isAllowed && !event.result.isForwardToServer) return
        runtime.chat.ran(player.asOnline(), event.result.command.orElse(event.command))
    }

    private fun text(message: Message) = runtime.messages.text(message).toComponent()

    companion object {
        private const val CONNECTION_CLOSED = "velocity.error.internal-server-connection-error"

        // Vanilla's reason when a server is at its player limit, and the text 1.8 servers such as PandaSpigot send.
        private const val SERVER_FULL = "multiplayer.disconnect.server_full"
        private const val LEGACY_SERVER_FULL = "The server is full!"

        // Vanilla's reason when a server stops, and the default of Bukkit servers' shutdown-message.
        private const val SERVER_CLOSED = "multiplayer.disconnect.server_shutdown"
        private const val BUKKIT_CLOSED = "Server closed"

        // 1.8 backends send their refusals as legacy text, which may reach the proxy with its codes still in it.
        private val LEGACY_CODE = Regex("§[0-9a-fk-or]", RegexOption.IGNORE_CASE)

        private val BACKEND_COMMAND =
            Regex(
                "^(ogcloud|oc)\\s+(${BackendCommand.entries.joinToString("|") { it.word }})(\\s.*)?$",
                RegexOption.IGNORE_CASE,
            )

        /** Whether a command line, without its slash, is one of a backend's, such as `/ogcloud npc ...`. */
        fun isBackendCommand(command: String): Boolean = BACKEND_COMMAND.matches(command.trim())
    }
}
