package io.ogwars.cloud.node.core.runtime

import io.ogwars.cloud.contracts.events.v1.NetworkSettingsUpdated
import io.ogwars.cloud.node.core.state.Backend
import io.ogwars.cloud.node.core.state.ServerDirectory
import io.ogwars.cloud.node.core.text.ChatAction
import io.ogwars.cloud.text.RichText
import java.util.UUID
import java.util.concurrent.CompletableFuture

/** A player on this node; a proxy knows each player's backend, null until they reach one and during every switch. */
data class OnlinePlayer(
    val uuid: UUID,
    val name: String,
    val serverId: String?,
)

/** One heartbeat's numbers; proxies report no tick rate. */
data class HeartbeatSample(
    val tps: Double,
    val mspt: Double,
    val memoryUsedBytes: Long,
    val memoryMaxBytes: Long,
) {
    companion object {
        /** A heartbeat of this moment, with the memory this JVM uses. */
        fun now(
            tps: Double = 0.0,
            mspt: Double = 0.0,
        ): HeartbeatSample {
            val memory = Runtime.getRuntime()
            return HeartbeatSample(tps, mspt, memory.totalMemory() - memory.freeMemory(), memory.maxMemory())
        }
    }
}

/**
 * What a platform adapter does for node-core. node-core calls it from its own threads; the adapter switches to the
 * server thread wherever its platform needs that.
 */
interface NodePlatform {
    fun onlinePlayers(): List<OnlinePlayer>

    /** Whether players can join yet. The first heartbeat waits for it, since the network sends them from then on. */
    fun takesPlayers(): Boolean = true

    fun sample(): HeartbeatSample

    /** Whether the player holds [node], through whichever permission system is active. */
    fun hasPermission(
        player: UUID,
        node: String,
    ): Boolean

    /** Shows text to an online player; false when the player is not here. */
    fun message(
        player: UUID,
        text: RichText,
    ): Boolean

    /** Runs a console command; completes with whether the platform knew it. */
    fun runConsoleCommand(command: String): CompletableFuture<Boolean>

    /** These players' ranks changed: their permissions, chat, tablist and who sees them need refreshing. */
    fun ranksChanged(players: Set<UUID>) = Unit

    fun settingsChanged(settings: NetworkSettingsUpdated) = Unit
}

/** A Velocity proxy; it registers the backends the directory finds. */
interface ProxyPlatform :
    NodePlatform,
    ServerDirectory.Listener {
    /** The same with parts to click. */
    fun message(
        player: UUID,
        text: RichText,
        actions: List<ChatAction>,
    ): Boolean

    /** Completes with whether the player got there; one who is changing servers already does not. */
    fun connect(
        player: UUID,
        backend: Backend,
    ): CompletableFuture<Boolean>

    fun kick(
        player: UUID,
        text: RichText,
    )
}

/** A world of a game server. */
interface ServerWorld {
    /** Whether the server saves this world by itself; may be set on any thread. */
    var autoSave: Boolean
}

/** A game server behind the proxies, on any platform. */
interface ServerPlatform : NodePlatform {
    /** Runs [task] where the platform allows work on the whole server. */
    fun onServerThread(task: () -> Unit)

    /** The worlds loaded now; asked for on the server thread. */
    fun worlds(): List<ServerWorld>

    /** Writes the worlds and players out as a regular save does; asked for on the server thread. */
    fun writeWorlds()

    /** Puts [player] where [target] stands; completes with false when that did not work, as when one of them left. */
    fun bringBeside(
        player: UUID,
        target: UUID,
    ): CompletableFuture<Boolean>

    /** Managed NPCs of this server's group changed, or may have while the gateway was away (T-0506). */
    fun npcsChanged() = Unit

    /** The same for portals (D-0361). */
    fun portalsChanged() = Unit
}
