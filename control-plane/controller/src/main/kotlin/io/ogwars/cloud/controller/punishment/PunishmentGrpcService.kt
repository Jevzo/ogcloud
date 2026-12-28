package io.ogwars.cloud.controller.punishment

import io.ogwars.cloud.contracts.internal.v1.GetPunishmentsRequest
import io.ogwars.cloud.contracts.internal.v1.GetPunishmentsResponse
import io.ogwars.cloud.contracts.internal.v1.PunishmentServiceGrpc
import io.ogwars.cloud.domain.punishment.Punishment
import io.ogwars.cloud.domain.punishment.PunishmentFilter
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.PunishmentStore
import io.ogwars.cloud.livestate.toProto
import io.grpc.Status
import io.grpc.stub.StreamObserver
import org.springframework.stereotype.Service
import java.time.Clock
import io.ogwars.cloud.contracts.node.v1.GetPunishmentsResponse as History

/** What moderators read about a player in game (internal gRPC, gateway only, D-0364). */
@Service
class PunishmentGrpcService(
    private val players: PlayerStore,
    private val punishments: PunishmentStore,
    private val clock: Clock,
) : PunishmentServiceGrpc.PunishmentServiceImplBase() {
    override fun getPunishments(
        request: GetPunishmentsRequest,
        response: StreamObserver<GetPunishmentsResponse>,
    ) {
        val player = players.findByName(request.request.playerName)
        if (player == null) {
            response.onError(Status.NOT_FOUND.withDescription("No such player").asRuntimeException())
            return
        }
        val filter = PunishmentFilter(playerUuid = player.uuid)
        val newest = punishments.list(filter, clock.instant(), before = null, limit = SHOWN)
        val history =
            History
                .newBuilder()
                .setPlayerName(player.name)
                .addAllPunishments(newest.map(Punishment::toProto))
        response.onNext(GetPunishmentsResponse.newBuilder().setResult(history).build())
        response.onCompleted()
    }

    private companion object {
        /** As many as one can read in the chat; the dashboard has them all. */
        const val SHOWN = 20
    }
}
