package io.ogwars.cloud.controller.consume

import io.ogwars.cloud.contracts.events.v1.ChatSaid
import io.ogwars.cloud.contracts.events.v1.GameState
import io.ogwars.cloud.contracts.events.v1.GameStateChanged
import io.ogwars.cloud.contracts.events.v1.KillServer
import io.ogwars.cloud.contracts.events.v1.NodeHeartbeat
import io.ogwars.cloud.contracts.events.v1.PlayerActivity
import io.ogwars.cloud.contracts.events.v1.PlayerConnected
import io.ogwars.cloud.contracts.events.v1.PlayerDisconnected
import io.ogwars.cloud.contracts.events.v1.PlayerSwitched
import io.ogwars.cloud.contracts.events.v1.PushTemplate
import io.ogwars.cloud.contracts.events.v1.RequestServer
import io.ogwars.cloud.contracts.events.v1.SaidLine
import io.ogwars.cloud.contracts.events.v1.ServerCommand
import io.ogwars.cloud.contracts.events.v1.StopServer
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.audit.ActorType
import io.ogwars.cloud.messaging.EventMetadataFactory
import java.time.Clock
import java.util.UUID

/** Builds the events the gateway and the API publish, stamped by [clock]. */
class Events(
    clock: Clock,
) {
    private val metadata = EventMetadataFactory(clock, { UUID.randomUUID() }, "test")
    val admin = Actor(ActorType.USER, "0192d2c1-0000-7000-8000-000000000001")

    /** The gateway speaks for a node's plugins. */
    val plugin = GATEWAY

    fun request(
        serverId: UUID,
        groupId: String,
        actor: Actor = admin,
    ): ServerCommand = command(serverId, actor).setRequest(RequestServer.newBuilder().setGroupId(groupId)).build()

    fun stop(serverId: UUID): ServerCommand =
        command(serverId).setStop(StopServer.newBuilder().setReason("admin")).build()

    fun kill(serverId: UUID): ServerCommand =
        command(serverId).setKill(KillServer.newBuilder().setReason("admin")).build()

    fun push(serverId: UUID): ServerCommand =
        command(serverId).setPushTemplate(PushTemplate.getDefaultInstance()).build()

    fun heartbeat(
        serverId: UUID,
        players: Int,
        gameState: GameState = GameState.GAME_STATE_UNSPECIFIED,
        vitals: NodeHeartbeat.Builder.() -> Unit = {},
    ): NodeHeartbeat =
        NodeHeartbeat
            .newBuilder()
            .setMetadata(metadata.create(GATEWAY))
            .setServerId(serverId.toString())
            .setPlayers(players)
            .setMaxPlayers(MAX_PLAYERS)
            .setGameState(gameState)
            .apply(vitals)
            .build()

    fun gameState(
        serverId: UUID,
        state: GameState,
    ): GameStateChanged =
        GameStateChanged
            .newBuilder()
            .setMetadata(metadata.create(GATEWAY))
            .setServerId(serverId.toString())
            .setGameState(state)
            .build()

    fun switched(
        player: UUID,
        proxy: UUID,
        to: UUID,
    ): PlayerActivity =
        activity(player)
            .setSwitched(PlayerSwitched.newBuilder().setProxyId(proxy.toString()).setToServerId(to.toString()))
            .build()

    fun connected(
        player: UUID,
        proxy: UUID,
    ): PlayerActivity = activity(player).setConnected(PlayerConnected.newBuilder().setProxyId(proxy.toString())).build()

    fun disconnected(
        player: UUID,
        proxy: UUID,
    ): PlayerActivity =
        activity(player).setDisconnected(PlayerDisconnected.newBuilder().setProxyId(proxy.toString())).build()

    fun chat(
        serverId: UUID,
        vararg lines: SaidLine.Builder,
    ): ChatSaid =
        ChatSaid
            .newBuilder()
            .setMetadata(metadata.create(GATEWAY))
            .setServerId(serverId.toString())
            .apply { lines.forEach(::addLines) }
            .build()

    private fun command(
        serverId: UUID,
        actor: Actor = admin,
    ) = ServerCommand.newBuilder().setMetadata(metadata.create(actor)).setServerId(serverId.toString())

    private fun activity(player: UUID) =
        PlayerActivity.newBuilder().setMetadata(metadata.create(GATEWAY)).setPlayerUuid(player.toString())

    private companion object {
        val GATEWAY = Actor.system("gateway")
        const val MAX_PLAYERS = 50
    }
}
