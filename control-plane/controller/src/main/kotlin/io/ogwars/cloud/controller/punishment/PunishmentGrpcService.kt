package io.ogwars.cloud.controller.punishment

import io.ogwars.cloud.contracts.internal.v1.GetPunishmentsRequest
import io.ogwars.cloud.contracts.internal.v1.GetPunishmentsResponse
import io.ogwars.cloud.contracts.internal.v1.PunishmentServiceGrpc
import io.ogwars.cloud.contracts.toTimestamp
import io.ogwars.cloud.domain.moderation.Case
import io.ogwars.cloud.domain.moderation.CaseFilter
import io.ogwars.cloud.domain.moderation.PlayerNote
import io.ogwars.cloud.domain.moderation.SecondAccount
import io.ogwars.cloud.domain.moderation.SecondAccounts
import io.ogwars.cloud.domain.punishment.Punishment
import io.ogwars.cloud.domain.punishment.PunishmentFilter
import io.ogwars.cloud.domain.store.CaseStore
import io.ogwars.cloud.domain.store.PlayerNoteStore
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.PunishmentStore
import io.ogwars.cloud.livestate.toProto
import io.ogwars.cloud.messaging.toUuid
import io.grpc.Status
import io.grpc.stub.StreamObserver
import org.springframework.stereotype.Service
import java.time.Clock
import java.util.UUID
import io.ogwars.cloud.contracts.node.v1.GetPunishmentsResponse as History
import io.ogwars.cloud.contracts.node.v1.PlayerNote as NoteMessage
import io.ogwars.cloud.contracts.node.v1.SecondAccount as AccountMessage

/** What moderators read about a player in game (internal gRPC, gateway only, D-0364). */
@Service
class PunishmentGrpcService(
    private val players: PlayerStore,
    private val punishments: PunishmentStore,
    private val notes: PlayerNoteStore,
    private val cases: CaseStore,
    private val secondAccounts: SecondAccounts,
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
        val now = clock.instant()
        val newest = punishments.list(filter, now, before = null, limit = SHOWN)
        val asking =
            request.request.actingPlayerUuid
                .takeIf(String::isNotEmpty)
                ?.toUuid("acting_player_uuid")
        val about = CaseFilter(playerUuid = player.uuid, notAbout = asking)
        val history =
            History
                .newBuilder()
                .setPlayerName(player.name)
                .addAllPunishments(newest.map(Punishment::toProto))
                .addAllNotes(notesAbout(player.uuid, asking).map(::message))
                .addAllCases(cases.list(about, before = null, limit = SHOWN_CASES).map(Case::toProto))
                .addAllSecondAccounts(
                    secondAccounts
                        .of(player.uuid, now)
                        .sortedBy { it.ban == null }
                        .take(SHOWN_ACCOUNTS)
                        .map(::message),
                )
        response.onNext(GetPunishmentsResponse.newBuilder().setResult(history).build())
        response.onCompleted()
    }

    /** Nobody learns what the team writes about them, as with cases. */
    private fun notesAbout(
        player: UUID,
        asking: UUID?,
    ) = if (player == asking) emptyList() else notes.list(player, SHOWN_NOTES)

    private fun message(note: PlayerNote): NoteMessage =
        NoteMessage
            .newBuilder()
            .setText(if (note.text.length > SHOWN_TEXT) note.text.take(SHOWN_TEXT) + "\u2026" else note.text)
            .setWrittenAt(note.writtenAt.toTimestamp())
            .setModerator(note.writtenBy.name.orEmpty())
            .build()

    private fun message(account: SecondAccount): AccountMessage =
        AccountMessage
            .newBuilder()
            .setPlayerName(account.playerName)
            .setJoinedAt(account.joinedAt.toTimestamp())
            .apply { account.ban?.let { setBan(it.toProto()) } }
            .build()

    private companion object {
        /** As many as one can read in the chat; the dashboard has them all. */
        const val SHOWN = 20
        const val SHOWN_NOTES = 5
        const val SHOWN_CASES = 5
        const val SHOWN_ACCOUNTS = 5
        const val SHOWN_TEXT = 200
    }
}
