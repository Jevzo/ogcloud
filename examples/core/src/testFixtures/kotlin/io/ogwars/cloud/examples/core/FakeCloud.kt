package io.ogwars.cloud.examples.core

import io.ogwars.cloud.sdk.GameState
import io.ogwars.cloud.sdk.GroupType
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
import io.ogwars.cloud.sdk.ServerState
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletableFuture.completedFuture
import java.util.concurrent.CompletableFuture.failedFuture

data class FakeServer(
    override val serverId: String,
    override val groupId: String,
    override val maxPlayers: Int,
    override var players: Int = 0,
    override var gameState: GameState = GameState.LOBBY,
    override var state: ServerState = ServerState.RUNNING,
) : ServerInfo {
    override val displayName = "$groupId-$serverId"
    override val groupType = GroupType.DYNAMIC
    override val profileId = "paper-26.3"
    override val host = "10.0.0.1"
    override val port = 25565
    override val groupMaintenance = false
}

data class FakeRank(
    override val id: String,
    override val chatPrefix: String,
    override val tabPrefix: String,
    override val nameFormat: String,
) : PlayerRank {
    override val name = id
    override val weight = 0
}

/** An OgCloud in memory, as plugins see it through the SDK. */
class FakeCloud {
    val channels = FakeChannels()
    val servers = mutableMapOf<String, FakeServer>()

    /** Where players are, by server; who hides is in [hidden] too. */
    val whereabouts = mutableMapOf<UUID, String>()
    val hidden = mutableSetOf<UUID>()
    val ranks = mutableMapOf<UUID, FakeRank>()

    /** What [Moderation.mayWrite] refuses. */
    val banned = mutableSetOf<String>()
    val asked = mutableListOf<Triple<UUID, String, String>>()

    /** The servers that plugins had started, by group, or why they get none. */
    val requested = mutableListOf<String>()
    var refusal: String? = null

    /** Takes a player to a server; to a group stands for its first server. */
    var onTransfer: (UUID, String) -> Unit = { _, _ -> }

    fun add(
        id: String,
        group: String,
        slots: Int,
        players: Int = 0,
        state: GameState = GameState.LOBBY,
    ) = FakeServer(id, group, slots, players, state).also { servers[id] = it }

    fun proxy(id: String): OgCloudProxy = object : FakeNode(this, id, "proxy", GroupType.PROXY), OgCloudProxy {}

    /** The side of a game server that is in [servers] already. */
    fun server(
        id: String,
        npcs: RuntimeNpcs,
    ): OgCloudServer =
        object : FakeNode(this, id, servers.getValue(id).groupId, GroupType.DYNAMIC), OgCloudServer {
            override var gameState = GameState.LOBBY
            override val npcs = npcs

            override fun pushTemplate(): CompletableFuture<Void> = throw UnsupportedOperationException()

            override fun stop(): CompletableFuture<Void> = throw UnsupportedOperationException()
        }
}

open class FakeNode(
    private val cloud: FakeCloud,
    override val serverId: String,
    override val groupId: String,
    override val groupType: GroupType,
) : OgCloudNode {
    override val liveChannels: LiveChannels get() = cloud.channels

    override fun servers(): CompletableFuture<List<ServerInfo>> = completedFuture(cloud.servers.values.toList())

    override fun servers(groupId: String): CompletableFuture<List<ServerInfo>> =
        completedFuture(cloud.servers.values.filter { it.groupId == groupId })

    override fun server(serverId: String): CompletableFuture<Optional<ServerInfo>> =
        completedFuture(Optional.ofNullable(cloud.servers[serverId]))

    override fun findPlayer(player: UUID): CompletableFuture<Optional<PlayerLocation>> =
        completedFuture(
            Optional
                .ofNullable(
                    cloud.whereabouts[player].takeUnless { player in cloud.hidden },
                ).map { Found(player, it) },
        )

    override fun findPlayer(name: String): CompletableFuture<Optional<PlayerLocation>> =
        throw UnsupportedOperationException()

    override fun rank(player: UUID): CompletableFuture<Optional<PlayerRank>> =
        completedFuture(Optional.ofNullable(cloud.ranks[player]))

    override fun requestServer(groupId: String): CompletableFuture<String> {
        cloud.refusal?.let { return failedFuture(OgCloudException(it)) }
        cloud.requested += groupId
        return completedFuture("new-${cloud.requested.size}")
    }

    override fun transferPlayer(
        player: UUID,
        serverId: String,
    ): CompletableFuture<Void> {
        cloud.onTransfer(player, serverId)
        return completedFuture(null)
    }

    override fun transferPlayerToGroup(
        player: UUID,
        groupId: String,
        strategy: RoutingStrategy?,
    ): CompletableFuture<Void> =
        transferPlayer(
            player,
            cloud.servers.values
                .first { it.groupId == groupId }
                .serverId,
        )

    override fun kickPlayer(
        player: UUID,
        message: String,
    ): CompletableFuture<Void> = throw UnsupportedOperationException()

    override fun onReady(action: Runnable) = action.run()

    override val moderation =
        object : Moderation {
            override fun isMuted(player: UUID): CompletableFuture<Boolean> = completedFuture(false)

            override fun mayWrite(
                player: UUID,
                text: String,
                to: String,
            ): CompletableFuture<Boolean> {
                cloud.asked += Triple(player, text, to)
                return completedFuture(text !in cloud.banned)
            }

            override fun punish(
                player: UUID,
                template: String,
            ): CompletableFuture<Void> = throw UnsupportedOperationException()

            override fun report(
                player: UUID,
                reason: String,
            ): CompletableFuture<Void> = throw UnsupportedOperationException()
        }

    private data class Found(
        override val player: UUID,
        private val server: String,
    ) : PlayerLocation {
        override val name = "somebody"
        override val proxyId = "p"
        override val serverId: Optional<String> = Optional.of(server)
    }
}
