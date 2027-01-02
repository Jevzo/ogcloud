package io.ogwars.cloud.node.core.sdk

import io.ogwars.cloud.contracts.ModerationLimits
import io.ogwars.cloud.contracts.events.v1.PushTemplate
import io.ogwars.cloud.contracts.events.v1.RequestServer
import io.ogwars.cloud.contracts.events.v1.StopServer
import io.ogwars.cloud.contracts.events.v1.TransferRequested
import io.ogwars.cloud.contracts.node.v1.AdminRequest
import io.ogwars.cloud.contracts.node.v1.GameStateUpdate
import io.ogwars.cloud.contracts.node.v1.PluginModeration
import io.ogwars.cloud.contracts.node.v1.ServerCommandRequest
import io.ogwars.cloud.contracts.node.v1.ServerCommandResult
import io.ogwars.cloud.contracts.node.v1.SessionRequest
import io.ogwars.cloud.node.client.NodeSession
import io.ogwars.cloud.node.core.moderation.MuteGuard
import io.ogwars.cloud.node.core.moderation.WritingGuard
import io.ogwars.cloud.node.core.permission.PermissionCache
import io.ogwars.cloud.node.core.query.NodeQueries
import io.ogwars.cloud.node.core.runtime.NodeIdentity
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.text.reason
import io.ogwars.cloud.sdk.GameState
import io.ogwars.cloud.sdk.LiveChannels
import io.ogwars.cloud.sdk.Moderation
import io.ogwars.cloud.sdk.OgCloudException
import io.ogwars.cloud.sdk.OgCloudNode
import io.ogwars.cloud.sdk.OgCloudProxy
import io.ogwars.cloud.sdk.OgCloudServer
import io.ogwars.cloud.sdk.PlayerLocation
import io.ogwars.cloud.sdk.PlayerRank
import io.ogwars.cloud.sdk.RoutingStrategy
import io.ogwars.cloud.sdk.RuntimeNpcs
import io.ogwars.cloud.sdk.ServerInfo
import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.text.TextField
import io.ogwars.cloud.text.toPlain
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import io.ogwars.cloud.contracts.node.v1.PlayerLocation as ProtoPlayerLocation
import io.ogwars.cloud.contracts.node.v1.ServerInfo as ProtoServerInfo

/** This node's players as its plugins may ask about them. */
internal class PluginPlayers(
    val permissions: PermissionCache,
    val mutes: MuteGuard,
    val writing: WritingGuard,
    val isHere: (UUID) -> Boolean,
    val tell: (UUID, RichText) -> Unit,
)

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
    private val players: PluginPlayers,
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

    override fun rank(player: UUID): CompletableFuture<Optional<PlayerRank>> {
        players.permissions
            .rank(
                player,
            )?.let { return CompletableFuture.completedFuture(Optional.of(it.group.toSdk())) }
        val group =
            queries.profile(player).thenCompose { profile ->
                profile?.let { queries.permissionGroup(it.permissionGroupId) }
                    ?: CompletableFuture.completedFuture(null)
            }
        return lookup(group) { Optional.ofNullable(it?.toSdk()) }
    }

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
        accepted(session.serverCommand(request)) { it.error }

    private fun <T> accepted(
        answer: CompletableFuture<T>,
        refusal: (T) -> String,
    ): CompletableFuture<T> =
        answer.handleAsync({ result, error ->
            if (error != null) throw OgCloudException(messages.text(Message.ERROR_NOT_CONNECTED).toPlain(), error)
            val refused = refusal(result)
            if (refused.isNotEmpty()) throw OgCloudException(messages.reason(refused).toPlain())
            result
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

    override val moderation: Moderation =
        object : Moderation {
            override fun isMuted(player: UUID): CompletableFuture<Boolean> {
                if (!reaches(player)) return failure(Message.ERROR_NOT_OWN_SERVER)
                players.mutes.isMuted(player)?.let { return CompletableFuture.completedFuture(it) }
                return lookup(queries.profile(player)) {
                    // Nobody keeps the profile of a player who is long gone, and "no" might be wrong then.
                    if (it == null) throw refusal(Message.ERROR_PLAYER_OFFLINE)
                    players.mutes.isMuted(it)
                }
            }

            override fun mayWrite(
                player: UUID,
                text: String,
                to: String,
            ): CompletableFuture<Boolean> {
                // Only the node a player is on knows their rank and what they said before.
                if (!players.isHere(player)) return failure(Message.ERROR_NOT_OWN_SERVER)
                val refusal = players.writing.said(player, text, to) ?: return CompletableFuture.completedFuture(true)
                players.tell(player, refusal)
                return CompletableFuture.completedFuture(false)
            }

            override fun punish(
                player: UUID,
                template: String,
            ): CompletableFuture<Void> {
                require(template.isNotBlank()) { "A template has a name" }
                return moderate(player) { setPunishTemplate(template) }
            }

            override fun report(
                player: UUID,
                reason: String,
            ): CompletableFuture<Void> {
                val plain = reason.trim()
                require(plain.length in 1..ModerationLimits.MAX_PLUGIN_REASON) {
                    "The reason must be 1 to ${ModerationLimits.MAX_PLUGIN_REASON} characters"
                }
                require(plain.none { it == '§' || it.category in UNREADABLE }) {
                    "The reason must be one line without '§' and invisible characters"
                }
                return moderate(player) { setReportReason(plain) }
            }
        }

    private fun moderate(
        player: UUID,
        what: PluginModeration.Builder.() -> Unit,
    ): CompletableFuture<Void> {
        if (!reaches(player)) return failure(Message.ERROR_NOT_OWN_SERVER)
        val asked = PluginModeration.newBuilder().setPlayerUuid(player.toString()).apply(what)
        return accepted(session.adminRequest(AdminRequest.newBuilder().setPlugin(asked))) { it.error }.thenAccept { }
    }

    /** Whether plugins here may move, kick and punish [player]; the gateway enforces the same rule (D-0208, D-0296). */
    protected open fun reaches(player: UUID): Boolean = true

    private fun transfer(
        player: UUID,
        request: TransferRequested.Builder,
    ): CompletableFuture<Void> {
        if (!reaches(player)) return failure(Message.ERROR_NOT_OWN_SERVER)
        val transfer = request.setPlayerUuid(player.toString())
        return if (session.send(SessionRequest.newBuilder().setTransfer(transfer).build())) {
            CompletableFuture.completedFuture(null)
        } else {
            failure(Message.ERROR_NOT_CONNECTED)
        }
    }

    private fun <T> failure(reason: Message): CompletableFuture<T> = CompletableFuture.failedFuture(refusal(reason))

    private fun refusal(reason: Message) = OgCloudException(messages.text(reason).toPlain())

    private companion object {
        /** Line breaks and what turns text around or hides in it; the gateway refuses the same. */
        val UNREADABLE =
            setOf(
                CharCategory.CONTROL,
                CharCategory.FORMAT,
                CharCategory.LINE_SEPARATOR,
                CharCategory.PARAGRAPH_SEPARATOR,
            )
    }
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
    private val players: PluginPlayers,
    override val npcs: RuntimeNpcs,
) : NodeApi(identity, queries, session, messages, liveChannels, ready, callbacks, players),
    OgCloudServer {
    override fun reaches(player: UUID) = players.isHere(player)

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
    players: PluginPlayers,
) : NodeApi(identity, queries, session, messages, liveChannels, ready, callbacks, players),
    OgCloudProxy
