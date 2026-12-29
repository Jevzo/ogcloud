package io.ogwars.cloud.bukkit

import io.ogwars.cloud.node.core.format.TeamTablist
import io.ogwars.cloud.node.core.forwarding.ForwardingTokens
import io.ogwars.cloud.node.core.forwarding.HandshakeVerdict
import io.ogwars.cloud.node.core.runtime.ServerRuntime
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.visibility.Sight
import io.ogwars.cloud.text.toLegacy
import com.destroystokyo.paper.event.player.PlayerHandshakeEvent
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.world.WorldUnloadEvent
import java.util.logging.Logger

/** The events every backend handles the same way: forwarded logins, joins, quits and worlds that go. */
class BackendListeners(
    private val runtime: ServerRuntime,
    private val tokens: ForwardingTokens,
    private val tablist: TeamTablist<Player>,
    private val sight: Sight<Player>,
    private val logger: Logger,
) : Listener {
    /** Only OgCloud's proxies may forward players here (D-0065); first, so no other plugin sees a forged login. */
    @EventHandler(priority = EventPriority.LOWEST)
    fun onHandshake(event: PlayerHandshakeEvent) {
        // It comes cancelled while settings.bungeecord is off, and the server would then take the login as it is, so the
        // check does not rest on that setting being there (D-0119). Our outcome stays a refusal until the token was
        // found good, whatever goes wrong here.
        event.isFailed = true
        event.isCancelled = false
        when (val verdict = tokens.check(event.originalHandshake)) {
            is HandshakeVerdict.Accepted -> {
                val login = verdict.login
                runtime.arriving(login)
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
        // Before the server tells anybody else of them.
        sight.joined(player)
        runtime.joined(player.uniqueId)
        tablist.show(player)
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onQuit(event: PlayerQuitEvent) {
        runtime.left(event.player.uniqueId)
        sight.forget(event.player.uniqueId)
        tablist.remove(event.player)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onWorldUnload(event: WorldUnloadEvent) = runtime.unloading(BukkitWorld(event.world))
}
