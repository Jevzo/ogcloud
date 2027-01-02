package io.ogwars.cloud.examples.proxy

import io.ogwars.cloud.examples.core.Signals
import io.ogwars.cloud.examples.core.Tell
import io.ogwars.cloud.examples.core.text.Texts
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ProxyServer
import net.kyori.adventure.text.Component
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Talks to players on whichever proxy they are. */
internal class Voice(
    private val proxy: ProxyServer,
    private val signals: Signals,
    private val texts: Texts,
) {
    /** Whom `/r` answers, for each player here. */
    private val partners = ConcurrentHashMap<UUID, UUID>()

    fun say(
        player: UUID,
        key: String,
        vararg values: Pair<String, Any>,
    ) = tell(listOf(player), texts.line(key, *values))

    fun say(
        players: Collection<UUID>,
        key: String,
        vararg values: Pair<String, Any>,
    ) = tell(players, texts.line(key, *values))

    /** With [from], a private message that `/r` answers. */
    fun tell(
        players: Collection<UUID>,
        text: Component,
        from: UUID? = null,
    ) {
        val (here, elsewhere) = players.partition { proxy.getPlayer(it).isPresent }
        here.forEach { deliver(it, text, from) }
        signals.tell(Tell(elsewhere, null, text, from))
    }

    /** Everybody on a server hears this, whichever proxies they came through. */
    fun announce(
        serverId: String,
        text: Component,
    ) = signals.tell(Tell(emptyList(), serverId, text, null))

    /** Words from another proxy, or an announcement of this one. */
    fun heard(tell: Tell) {
        tell.players.forEach { deliver(it, tell.text, tell.from) }
        if (tell.server != null) {
            proxy.allPlayers.filter { it.serverId == tell.server }.forEach { it.sendMessage(tell.text) }
        }
    }

    fun partnerOf(player: UUID): UUID? = partners[player]

    fun nowWith(
        player: UUID,
        partner: UUID,
    ) {
        partners[player] = partner
    }

    fun forget(player: UUID) {
        partners.remove(player)
    }

    private fun deliver(
        player: UUID,
        text: Component,
        from: UUID?,
    ) {
        val there: Player = proxy.getPlayer(player).orElse(null) ?: return
        there.sendMessage(text)
        if (from != null) partners[player] = from
    }
}
