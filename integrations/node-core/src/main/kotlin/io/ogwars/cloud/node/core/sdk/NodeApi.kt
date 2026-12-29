package io.ogwars.cloud.node.core.sdk

import io.ogwars.cloud.contracts.events.v1.PushTemplate
import io.ogwars.cloud.contracts.events.v1.RequestServer
import io.ogwars.cloud.contracts.events.v1.StopServer
import io.ogwars.cloud.contracts.events.v1.TransferRequested
import io.ogwars.cloud.contracts.node.v1.GameStateUpdate
import io.ogwars.cloud.contracts.node.v1.ServerCommandRequest
import io.ogwars.cloud.contracts.node.v1.ServerCommandResult
import io.ogwars.cloud.contracts.node.v1.SessionRequest
import io.ogwars.cloud.node.client.NodeSession
import io.ogwars.cloud.node.core.query.NodeQueries
import io.ogwars.cloud.node.core.runtime.NodeIdentity
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.text.reason
import io.ogwars.cloud.sdk.GameState
import io.ogwars.cloud.sdk.LiveChannels
import io.ogwars.cloud.sdk.OgCloudException
import io.ogwars.cloud.sdk.OgCloudNode
import io.ogwars.cloud.sdk.OgCloudProxy
import io.ogwars.cloud.sdk.OgCloudServer
import io.ogwars.cloud.sdk.PlayerLocation
import io.ogwars.cloud.sdk.RoutingStrategy
import io.ogwars.cloud.sdk.RuntimeNpcs
import io.ogwars.cloud.sdk.ServerInfo
import io.ogwars.cloud.text.TextField
import io.ogwars.cloud.text.toPlain
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import io.ogwars.cloud.contracts.node.v1.PlayerLocation as ProtoPlayerLocation
import io.ogwars.cloud.contracts.node.v1.ServerInfo as ProtoServerInfo

/**
 * The SDK (D-0131) over node-core: lookups ask the gateway, commands go through the session. Plugin callbacks run on
 * [callbacks], never on the session's gRPC thread, so a slow plugin cannot stall the session.
 */
internal open class NodeApi(
    private val identity: NodeIdentity,
    private val queries: NodeQueries,
    protected val session: NodeSession,
    private val messages: Messages,
    override val liveChannels: LiveChannels,
    private val ready: CompletableFuture<Unit>,
    private val callbacks: Executor,
) : OgCloudNode {
    private val log = System.getLogger(NodeApi::class.java.name)

    override val serverId: String get() = identity.serverId
    override val groupId: String get() = identity.groupId
    override val groupType get() = identity.groupType

    override fun servers(): CompletableFuture<List<ServerInfo>> =
        lookup(queries.servers()) { it.mapNotNull(ProtoServerInfo::toSdk) }

    override fun servers(groupId: String): CompletableFuture<List<ServerInfo>> =
        lookup(queries.servers(groupId)) { it.mapNotNull(ProtoServerInfo::toSdk) }

    override fun server(serverId: String): CompletableFuture<Optional<ServerInfo>> =
        lookup(queries.server(serverId)) { Optional.ofNullable(it?.toSdk()) }

    override fun findPlayer(player: UUID): CompletableFuture<Optional<PlayerLocation>> =
        lookup(queries.findPlayer(player), ::visible)

    override fun findPlayer(name: String): CompletableFuture<Optional<PlayerLocation>> =
        lookup(queries.findPlayer(name), ::visible)

    /** Whatever a plugin does with a moderator who hides, players might read it (D-0363). */
    private fun visible(location: ProtoPlayerLocation?): Optional<PlayerLocation> =
        Optional.ofNullable(location?.takeUnless { it.hidden }?.toSdk())

    override fun requestServer(groupId: String): CompletableFuture<String> =
        command(ServerCommandRequest.newBuilder().setRequest(RequestServer.newBuilder().setGroupId(groupId)))
            .thenApply { it.serverId }

    override fun transferPlayer(
        player: UUID,
        serverId: String,
    ) = transfer(player, TransferRequested.newBuilder().setServerId(serverId))

    override fun transferPlayerToGroup(
        player: UUID,
        groupId: String,
        strategy: RoutingStrategy?,
    ) = transfer(
        player,
        TransferRequested
            .newBuilder()
            .setGroupId(groupId)
            .apply { strategy?.let { setRoutingStrategy(it.toProto()) } },
    )

    override fun onReady(action: Runnable) {
        ready.thenRunAsync(action, callbacks).exceptionally { error ->
            log.log(System.Logger.Level.WARNING, "A plugin's onReady action failed", error)
            null
        }
    }

    /** Plugins cannot name the gateway's own exceptions, so a failed lookup is an [OgCloudException] like the rest. */
    private fun <F, T> lookup(
        query: CompletableFuture<F>,
        toSdk: (F) -> T,
    ): CompletableFuture<T> =
        query.handleAsync({ found, error ->
            if (error != null) throw OgCloudException(messages.text(Message.ERROR_UNAVAILABLE).toPlain(), error)
            toSdk(found)
        }, callbacks)

    /** Sends a server command; a refusal fails the future with an [OgCloudException] in the catalog's plain words. */
    protected fun command(request: ServerCommandRequest.Builder): CompletableFuture<ServerCommandResult> =
        session.serverCommand(request).handleAsync({ result, error ->
            when {
                error != null -> throw OgCloudException(messages.text(Message.ERROR_NOT_CONNECTED).toPlain(), error)
                result.error.isNotEmpty() -> throw OgCloudException(messages.reason(result.error).toPlain())
                else -> result
            }
        }, callbacks)

    override fun kickPlayer(
        player: UUID,
        message: String,
    ): CompletableFuture<Void> {
        // An empty kick message would show the network's shutdown text on the proxy.
        require(message.isNotBlank()) { "A kick message must not be blank" }
        TextField.KICK_MESSAGE.require("Kick message", message)
        return transfer(player, TransferRequested.newBuilder().setKickMessage(message))
    }

    /** Whether this node may move and kick [player]; the gateway enforces the same rule (D-0208, D-0296). */
    protected open fun mayMove(player: UUID): Boolean = true

    private fun transfer(
        player: UUID,
        request: TransferRequested.Builder,
    ): CompletableFuture<Void> {
        if (!mayMove(player)) return failure(Message.ERROR_NOT_OWN_SERVER)
        val transfer = request.setPlayerUuid(player.toString())
        return if (session.send(SessionRequest.newBuilder().setTransfer(transfer).build())) {
            CompletableFuture.completedFuture(null)
        } else {
            failure(Message.ERROR_NOT_CONNECTED)
        }
    }

    private fun failure(reason: Message): CompletableFuture<Void> =
        CompletableFuture.failedFuture(OgCloudException(messages.text(reason).toPlain()))
}

/** A game server's SDK on any platform; the platform adapter brings the runtime NPCs. */
internal class ServerApi(
    identity: NodeIdentity,
    queries: NodeQueries,
    session: NodeSession,
    messages: Messages,
    liveChannels: LiveChannels,
    ready: CompletableFuture<Unit>,
    callbacks: Executor,
    override val npcs: RuntimeNpcs,
    private val isHere: (UUID) -> Boolean,
) : NodeApi(identity, queries, session, messages, liveChannels, ready, callbacks),
    OgCloudServer {
    override fun mayMove(player: UUID) = isHere(player)

    @Volatile
    private var state = GameState.LOBBY

    override var gameState: GameState
        get() = state
        set(value) {
            state = value
            // At once; the heartbeats repeat it, so a lost one matters for seconds only (D-0326).
            val update = GameStateUpdate.newBuilder().setGameState(value.toProto())
            session.send(SessionRequest.newBuilder().setGameState(update).build())
        }

    override fun pushTemplate(): CompletableFuture<Void> =
        command(ServerCommandRequest.newBuilder().setPushTemplate(PushTemplate.getDefaultInstance())).thenAccept { }

    override fun stop(): CompletableFuture<Void> =
        command(ServerCommandRequest.newBuilder().setStop(StopServer.newBuilder().setReason(STOP_REASON)))
            .thenAccept { }

    private companion object {
        const val STOP_REASON = "plugin"
    }
}

internal class ProxyApi(
    identity: NodeIdentity,
    queries: NodeQueries,
    session: NodeSession,
    messages: Messages,
    liveChannels: LiveChannels,
    ready: CompletableFuture<Unit>,
    callbacks: Executor,
) : NodeApi(identity, queries, session, messages, liveChannels, ready, callbacks),
    OgCloudProxy
