package io.ogwars.cloud.node.core.runtime

import io.ogwars.cloud.contracts.node.v1.NpcChangeRequest
import io.ogwars.cloud.contracts.node.v1.PortalChangeRequest
import io.ogwars.cloud.contracts.node.v1.SessionRequest
import io.ogwars.cloud.contracts.node.v1.Welcome
import io.ogwars.cloud.node.client.NodeSession
import io.ogwars.cloud.node.client.SessionListener
import io.ogwars.cloud.node.core.query.NodeQueries
import io.ogwars.cloud.node.core.sdk.ServerApi
import io.ogwars.cloud.node.core.sdk.toProto
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.text.StoredTexts
import io.ogwars.cloud.sdk.OgCloudServer
import io.ogwars.cloud.sdk.RuntimeNpcs
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.ScheduledExecutorService

/**
 * A game server's runtime on any platform: ranks of the players here, game state, NPC updates, and worlds that stay still
 * while they are read. [data] is the server's directory, where it runs; [files] looks into it, on a thread of its own, so
 * that a volume that hangs does not silence the heartbeats.
 */
class ServerRuntime(
    identity: NodeIdentity,
    private val platform: ServerPlatform,
    queries: NodeQueries,
    messages: Messages,
    texts: StoredTexts,
    scheduler: ScheduledExecutorService,
    callbacks: Executor,
    npcs: RuntimeNpcs,
    data: Path = Path.of(""),
    private val files: ScheduledExecutorService = daemonScheduler("ogcloud-files"),
    nanoTime: () -> Long = System::nanoTime,
    clock: Clock = Clock.systemUTC(),
    sessionOf: (SessionListener) -> NodeSession,
) : NodeRuntime(identity, platform, queries, messages, texts, scheduler, callbacks, clock, sessionOf) {
    private val server =
        ServerApi(identity, queries, session, messages, live, ready, callbacks, npcs) { player ->
            platform.onlinePlayers().any { it.uuid == player }
        }
    override val api: OgCloudServer = server
    override val gameState get() = server.gameState.toProto()
    private val worldHold = WorldHold(data, platform, nanoTime)

    override fun startTasks() = every(HOLD_CHECK, "world hold", files, worldHold::check)

    /** On the server thread, before the server saves its worlds a last time; [close] may come after that. */
    fun stopping() = worldHold.close()

    override fun close() {
        stopping()
        super.close()
        files.shutdown()
    }

    /** On the server thread, before the server saves [world] and forgets it. */
    fun unloading(world: ServerWorld) = worldHold.unloading(world)

    fun joined(player: UUID) = loadRank(player)

    fun left(player: UUID) = permissions.unload(player)

    /** Sends an in-game admin's NPC change for the API (D-0129); false while the session is down. */
    fun requestNpcChange(change: NpcChangeRequest.Builder): Boolean =
        session.send(SessionRequest.newBuilder().setNpcChange(change).build())

    /** The same for a portal (D-0361). */
    fun requestPortalChange(change: PortalChangeRequest.Builder): Boolean =
        session.send(SessionRequest.newBuilder().setPortalChange(change).build())

    // The gateway does not replay what changed before a session opened.
    override fun welcomed(welcome: Welcome) {
        npcsChanged()
        portalsChanged()
    }

    override fun npcsChanged() = platform.npcsChanged()

    override fun portalsChanged() = platform.portalsChanged()

    private companion object {
        val HOLD_CHECK: Duration = Duration.ofSeconds(1)
    }
}
