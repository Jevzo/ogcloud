package io.ogwars.cloud.controller.cases

import io.ogwars.cloud.contracts.internal.v1.CaseServiceGrpc
import io.ogwars.cloud.contracts.internal.v1.ListCasesRequest
import io.ogwars.cloud.contracts.internal.v1.ListCasesResponse
import io.ogwars.cloud.domain.moderation.Case
import io.ogwars.cloud.domain.moderation.CaseFilter
import io.ogwars.cloud.domain.moderation.CaseState
import io.ogwars.cloud.domain.store.CaseStore
import io.ogwars.cloud.livestate.toProto
import io.ogwars.cloud.messaging.toUuid
import io.grpc.stub.StreamObserver
import org.springframework.stereotype.Service
import java.util.UUID
import io.ogwars.cloud.contracts.node.v1.ListCasesResponse as CaseList

/** The cases moderators in game can work on (internal gRPC, gateway only, D-0363). */
@Service
class CaseGrpcService(
    private val cases: CaseStore,
) : CaseServiceGrpc.CaseServiceImplBase() {
    override fun listCases(
        request: ListCasesRequest,
        response: StreamObserver<ListCasesResponse>,
    ) {
        val asking = request.request.actingPlayerUuid.toUuid("acting_player_uuid")
        val filter = CaseFilter(states = setOf(CaseState.OPEN, CaseState.TAKEN), notAbout = asking)
        val waiting = cases.list(filter, before = null, limit = Int.MAX_VALUE)
        val shown = waiting.sortedWith(compareBy({ it.rankFor(asking) }, Case::number)).take(SHOWN)
        val list = CaseList.newBuilder().addAllCases(shown.map(Case::toProto)).setMore(waiting.size - shown.size)
        response.onNext(ListCasesResponse.newBuilder().setResult(list).build())
        response.onCompleted()
    }

    private fun Case.rankFor(asking: UUID) =
        when {
            holder?.player == asking -> 0
            state == CaseState.OPEN -> 1
            else -> 2
        }

    private companion object {
        /** As many as one can read in the chat; the dashboard has them all. */
        const val SHOWN = 10
    }
}
