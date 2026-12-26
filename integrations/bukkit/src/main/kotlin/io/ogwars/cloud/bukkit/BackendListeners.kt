package io.ogwars.cloud.bukkit

import io.ogwars.cloud.node.core.format.TeamTablist
import io.ogwars.cloud.node.core.forwarding.ForwardingTokens
import io.ogwars.cloud.node.core.forwarding.HandshakeVerdict
import io.ogwars.cloud.node.core.runtime.ServerRuntime
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.text.toLegacy
import com.destroystokyo.paper.event.player.PlayerHandshakeEvent
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import java.util.logging.Logger

/** The events every backend handles the same way: forwarded logins, joins and quits. */
class BackendListeners(
    private val runtime: ServerRuntime,
    private val tokens: ForwardingTokens,
    private val tablist: TeamTablist<Player>,
    private val logger: Logger,
) : Listener {
    /** Only OgCloud's proxies may forward players here (D-0065); first, so no other plugin sees a forged login. */
    @EventHandler(priority = EventPriority.LOWEST)
    fun onHandshake(event: PlayerHandshakeEvent) {
        // Paper fires this cancelled while settings.bungeecord is on (D-0119) and then parses the raw handshake itself,
        // which accepts any login and keeps the token in the profile; uncancelled, it takes our outcome. That stays a
        // refusal until the token was found good, whatever goes wrong here.
        event.isFailed = true
        event.isCancelled = false
        when (val verdict = tokens.check(event.originalHandshake)) {
            is HandshakeVerdict.Accepted -> {
                val login = verdict.login
                event.serverHostname = login.serverHostname
                event.socketAddressHostname = login.address
                event.uniqueId = login.uuid
                event.propertiesJson = login.propertiesJson
                event.isFailed = false
            }

            is HandshakeVerdict.Refused -> {
                logger.warning("Refused a handshake from ${event.originalSocketAddressHostname}: ${verdict.reason}")
                // The 1.8 API the shared code targets takes only a string, so Paper gets nearest-colour legacy text too.
                event.failMessage = runtime.messages.text(Message.KICK_LOGIN_FAILED).toLegacy()
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onJoin(event: PlayerJoinEvent) = joined(event.player)

    /** Also for the players who are online already when a `/reload` starts OgCloud again. */
    fun joined(player: Player) {
        PermissionInjector.inject(player) { p, node ->
            runtime.permissions.decide(p.uniqueId, node, runtime.network.settings.permissionSystemEnabled)
        }
        runtime.joined(player.uniqueId)
        tablist.show(player)
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onQuit(event: PlayerQuitEvent) {
        runtime.left(event.player.uniqueId)
        tablist.remove(event.player)
    }
}
