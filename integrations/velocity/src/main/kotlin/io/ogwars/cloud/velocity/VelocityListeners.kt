package io.ogwars.cloud.velocity

import io.ogwars.cloud.contracts.PermissionNodes
import io.ogwars.cloud.node.core.permission.Decision
import io.ogwars.cloud.node.core.routing.Route
import io.ogwars.cloud.node.core.runtime.LoginDecision
import io.ogwars.cloud.node.core.runtime.ProxyRuntime
import io.ogwars.cloud.node.core.text.Message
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
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent
import com.velocitypowered.api.event.player.ServerConnectedEvent
import com.velocitypowered.api.permission.PermissionFunction
import com.velocitypowered.api.permission.PermissionProvider
import com.velocitypowered.api.permission.Tristate
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ProxyServer
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TranslatableComponent
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer

/** Velocity's events, handed to node-core's proxy runtime. */
internal class VelocityListeners(
    private val proxy: ProxyServer,
    private val runtime: ProxyRuntime,
) {
    /** Waits for the controller's verdict (maintenance, rank) without holding a Velocity thread. */
    @Subscribe
    fun onLogin(event: LoginEvent): EventTask? {
        if (!event.result.isAllowed) return null
        val player = event.player
        val address = player.remoteAddress.address.hostAddress
        val login =
            runtime.login(player.uniqueId, player.username, player.protocolVersion.protocol, address) {
                player.hasPermission(PermissionNodes.MAINTENANCE_BYPASS)
            }
        val decided =
            login.thenAccept { decision ->
                if (decision is LoginDecision.Denied) {
                    event.result = ResultedEvent.ComponentResult.denied(decision.message.toComponent())
                }
            }
        return EventTask.resumeWhenComplete(decided)
    }

    @Subscribe
    fun onPostLogin(event: PostLoginEvent) {
        val player = event.player
        runtime.joined(player.uniqueId, player.username, player.protocolVersion.protocol)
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

    /**
     * Only players who completed the login were reported, so only they are reported gone; an abandoned login still
     * drops the rank it loaded. A conflicting login leaves the live player with the same id alone.
     */
    @Subscribe
    fun onDisconnect(event: DisconnectEvent) {
        when (event.loginStatus) {
            in REPORTED_LOGINS -> runtime.left(event.player.uniqueId)
            in ABANDONED_LOGINS -> runtime.loginAbandoned(event.player.uniqueId)
            else -> Unit
        }
    }

    /**
     * A backend that kicks with a reason has the last word, as in v1. One that went down sends its players, those
     * still joining included, to another default-group server; a player who was only switching to it stays where they
     * are. A full backend that turns away a player who has no server to stay on, as Paper does at the end of a switch,
     * sends them to another backend of its group instead (D-0142), or tells them that there is none (D-0311).
     */
    @Subscribe
    fun onKickedFromServer(event: KickedFromServerEvent) {
        if (event.player.currentServer.isEmpty && event.result is KickedFromServerEvent.DisconnectPlayer &&
            isFull(event)
        ) {
            val route = runtime.refused(event.player.uniqueId, event.server.serverInfo.name)
            event.result = sentOn(route, Component.empty(), Message.KICK_NO_SERVERS)
            return
        }
        if (!wentDown(event)) return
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

    /** `/ogcloud npc` belongs to the backend's plugin, so the proxy passes it on (v1 bug 4). */
    @Subscribe
    fun onCommand(event: CommandExecuteEvent) {
        if (isBackendCommand(event.command)) event.result = CommandExecuteEvent.CommandResult.forwardToServer()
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

        private val REPORTED_LOGINS =
            setOf(DisconnectEvent.LoginStatus.SUCCESSFUL_LOGIN, DisconnectEvent.LoginStatus.PRE_SERVER_JOIN)
        private val ABANDONED_LOGINS =
            setOf(
                DisconnectEvent.LoginStatus.CANCELLED_BY_USER,
                DisconnectEvent.LoginStatus.CANCELLED_BY_USER_BEFORE_COMPLETE,
                DisconnectEvent.LoginStatus.CANCELLED_BY_PROXY,
            )
        private val BACKEND_COMMAND = Regex("^(ogcloud|oc)\\s+npc(\\s.*)?$", RegexOption.IGNORE_CASE)

        /** Whether a command line, without its slash, is a backend's `/ogcloud npc ...`. */
        fun isBackendCommand(command: String): Boolean = BACKEND_COMMAND.matches(command.trim())
    }
}
