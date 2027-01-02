package io.ogwars.cloud.examples.proxy

import com.velocitypowered.api.event.EventTask
import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.connection.DisconnectEvent
import com.velocitypowered.api.event.connection.PostLoginEvent
import com.velocitypowered.api.event.player.ServerPostConnectEvent
import com.velocitypowered.api.event.player.ServerPreConnectEvent
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Velocity's events. Players never wait longer than [PATIENCE] for the database, and go on without it. */
internal class NetworkListeners(
    private val modules: NetworkModules,
) {
    @Subscribe
    fun onPostLogin(event: PostLoginEvent): EventTask = waitFor("note an arrival", modules.arrived(event.player)) {}

    /** After OgCloud, which keeps players out of servers in maintenance. */
    @Subscribe(priority = AFTER_OGCLOUD)
    fun onServerPreConnect(event: ServerPreConnectEvent): EventTask? {
        val to = event.result.server.orElse(null) ?: return null
        val from = event.previousServer ?: return null
        val goes = modules.goes(event.player, from.serverInfo.name, to.serverInfo.name)
        return waitFor("plan a party's way", goes) { server ->
            if (server == to.serverInfo.name) return@waitFor
            event.result =
                modules
                    .server(server)
                    .map(ServerPreConnectEvent.ServerResult::allowed)
                    .orElseGet(ServerPreConnectEvent.ServerResult::denied)
        }
    }

    @Subscribe
    fun onServerPostConnect(event: ServerPostConnectEvent) {
        event.player.serverId?.let { modules.moved(event.player, it) }
    }

    @Subscribe
    fun onDisconnect(event: DisconnectEvent) = modules.left(event.player)

    private fun <T> waitFor(
        what: String,
        answer: CompletableFuture<T>,
        then: (T) -> Unit,
    ): EventTask =
        EventTask.resumeWhenComplete(
            answer.orTimeout(PATIENCE, TimeUnit.SECONDS).thenAccept(then).exceptionally { error ->
                log.log(System.Logger.Level.WARNING, "Could not $what", error)
                null
            },
        )

    private companion object {
        const val PATIENCE = 3L
        const val AFTER_OGCLOUD: Short = -100
        val log: System.Logger = System.getLogger(NetworkListeners::class.java.name)
    }
}
