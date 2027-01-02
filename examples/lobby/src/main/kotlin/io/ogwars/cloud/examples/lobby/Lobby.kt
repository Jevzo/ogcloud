package io.ogwars.cloud.examples.lobby

import io.ogwars.cloud.examples.api.Network
import io.ogwars.cloud.examples.core.data.Database
import io.ogwars.cloud.examples.core.party.Places
import io.ogwars.cloud.examples.core.player.Names
import io.ogwars.cloud.examples.core.text.Texts
import io.ogwars.cloud.sdk.OgCloudServer
import org.bukkit.Server
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import java.time.Clock
import java.util.concurrent.CompletableFuture

/** What every part of the lobby works with. */
internal class Lobby(
    val plugin: Plugin,
    val ogcloud: OgCloudServer,
    val network: Network,
    val database: Database,
    val texts: Texts,
    val clock: Clock,
) {
    val server: Server get() = plugin.server
    val names = Names(ogcloud, clock)
    val places = Places(ogcloud, clock)

    fun tell(
        player: Player,
        key: String,
        vararg values: Pair<String, Any>,
    ) = player.sendMessage(texts.line(key, *values))

    /** Goes on with the [answer] to something [player] did, on the server's own thread, if they are still there by then. */
    fun <T> then(
        player: Player,
        answer: CompletableFuture<T>,
        next: (T) -> Unit,
    ) = await(player, answer, next) { tell(player, "broken") }

    /** As [then], for what nobody asked for and nobody has to hear about when it fails. */
    fun <T> quietly(
        player: Player,
        answer: CompletableFuture<T>,
        next: (T) -> Unit,
    ) = await(player, answer, next) {}

    private fun <T> await(
        player: Player,
        answer: CompletableFuture<T>,
        next: (T) -> Unit,
        failed: () -> Unit,
    ) {
        answer.whenComplete { value, error ->
            onServer {
                if (!player.isConnected) return@onServer
                if (error != null) {
                    log.log(System.Logger.Level.WARNING, "No answer for ${player.name}: $error")
                    failed()
                    return@onServer
                }
                try {
                    next(value)
                } catch (e: Exception) {
                    log.log(System.Logger.Level.WARNING, "Something did not work for ${player.name}", e)
                    failed()
                }
            }
        }
    }

    /** Now or with the next tick, but not any more once the server stops. */
    fun onServer(task: () -> Unit) {
        when {
            server.isPrimaryThread -> task()
            plugin.isEnabled -> server.scheduler.runTask(plugin, Runnable(task))
        }
    }

    fun repeat(
        ticks: Long,
        task: () -> Unit,
    ) {
        server.scheduler.runTaskTimer(plugin, Runnable(task), ticks, ticks)
    }

    companion object {
        const val SECOND = 20L
        private val log = System.getLogger(Lobby::class.java.name)
    }
}
