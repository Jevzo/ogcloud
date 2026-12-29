package io.ogwars.cloud.controller.punishment

import io.ogwars.cloud.contracts.internal.v1.GetPunishmentsRequest
import io.ogwars.cloud.contracts.internal.v1.GetPunishmentsResponse
import io.ogwars.cloud.contracts.node.v1.SecondAccount
import io.ogwars.cloud.contracts.toTimestamp
import io.ogwars.cloud.controller.lifecycle.MutableClock
import io.ogwars.cloud.controller.readmodel.InMemoryPlayerStore
import io.ogwars.cloud.domain.moderation.Case
import io.ogwars.cloud.domain.moderation.CaseFilter
import io.ogwars.cloud.domain.moderation.PlayerNote
import io.ogwars.cloud.domain.moderation.SecondAccounts
import io.ogwars.cloud.domain.moderation.TeamText
import io.ogwars.cloud.domain.permission.PlayerRank
import io.ogwars.cloud.domain.punishment.MODERATOR
import io.ogwars.cloud.domain.punishment.Moderator
import io.ogwars.cloud.domain.punishment.PunishmentKind
import io.ogwars.cloud.domain.punishment.Sentence
import io.ogwars.cloud.domain.server.T0
import io.ogwars.cloud.domain.store.AddressStore
import io.ogwars.cloud.domain.store.CaseStore
import io.ogwars.cloud.domain.store.PlayerNoteStore
import io.ogwars.cloud.domain.store.Sharing
import io.ogwars.cloud.livestate.toProto
import io.grpc.Status
import io.grpc.stub.StreamObserver
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Test
import java.util.UUID
import io.ogwars.cloud.contracts.node.v1.PlayerNote as NoteMessage

class PunishmentGrpcServiceTest {
    private val players = InMemoryPlayerStore()
    private val punishments = InMemoryPunishmentStore(players)
    private val notes = mockk<PlayerNoteStore>()
    private val cases = mockk<CaseStore>()
    private val addresses = mockk<AddressStore>()
    private val service =
        PunishmentGrpcService(
            players,
            punishments,
            notes,
            cases,
            SecondAccounts(addresses, punishments, maxAccounts = 20),
            MutableClock(T0),
        )
    private val response = mockk<StreamObserver<GetPunishmentsResponse>>(relaxed = true)

    @Test
    fun `a player's newest punishments come first, under the name they have now`() {
        val rita = UUID.randomUUID()
        players.recordSeen(rita, "Rita", T0, PlayerRank(rita, "default", null))
        (1..25).forEach { time ->
            punishments.add(UUID.randomUUID(), rita, MODERATOR, T0, null) {
                Sentence(PunishmentKind.KICK, "Rude $time", null)
            }
        }

        val note = PlayerNote(UUID.randomUUID(), rita, "Says sorry", Moderator(MODERATOR.actor, null), T0)
        val long = note.copy(text = "x".repeat(TeamText.MAX_LENGTH))
        every { notes.list(rita, 5) } returns listOf(note, long)
        val asking = UUID.randomUUID()
        val case = case(rita)
        every { cases.list(CaseFilter(playerUuid = rita, notAbout = asking), null, 5) } returns listOf(case)

        val banned = UUID.randomUUID()
        players.recordSeen(banned, "Nova", T0, PlayerRank(banned, "default", null))
        val ban =
            punishments.add(UUID.randomUUID(), banned, MODERATOR, T0, null) {
                Sentence(PunishmentKind.BAN, "Cheating", null)
            }
        every { addresses.sharing(rita, 20) } returns
            listOf(Sharing(banned, "Nova", T0), Sharing(UUID.randomUUID(), "Alex", T0))

        service.getPunishments(of("rITA", asking), response)

        val answer = slot<GetPunishmentsResponse>()
        verify { response.onNext(capture(answer)) }
        answer.captured.result.playerName shouldBe "Rita"
        answer.captured.result.punishmentsList
            .map { it.reason } shouldBe (25 downTo 6).map { "Rude $it" }
        answer.captured.result.casesList shouldBe listOf(case.toProto())
        answer.captured.result.secondAccountsList shouldBe
            listOf(
                SecondAccount
                    .newBuilder()
                    .setPlayerName("Nova")
                    .setJoinedAt(T0.toTimestamp())
                    .setBan(ban.toProto())
                    .build(),
            )
        // The end of a long one is read in the dashboard.
        answer.captured.result.notesList shouldBe
            listOf("Says sorry", "x".repeat(200) + "\u2026").map {
                NoteMessage
                    .newBuilder()
                    .setText(it)
                    .setWrittenAt(T0.toTimestamp())
                    .build()
            }
    }

    @Test
    fun `nobody reads what the team noted about them`() {
        val rita = UUID.randomUUID()
        players.recordSeen(rita, "Rita", T0, PlayerRank(rita, "default", null))
        every { cases.list(any(), null, any()) } returns emptyList()
        every { addresses.sharing(rita, any()) } returns emptyList()

        service.getPunishments(of("Rita", rita), response)

        verify { response.onNext(match { it.result.notesCount == 0 }) }
        verify(exactly = 0) { notes.list(any(), any()) }
    }

    @Test
    fun `of many second accounts the banned ones come first`() {
        val rita = UUID.randomUUID()
        val accounts = List(7) { UUID.randomUUID() }
        listOf(rita, accounts.last()).forEach { banned ->
            players.recordSeen(banned, "p$banned".take(16), T0, PlayerRank(banned, "default", null))
            punishments.add(UUID.randomUUID(), banned, MODERATOR, T0, null) {
                Sentence(PunishmentKind.BAN, "Cheating", null)
            }
        }
        players.recordSeen(rita, "Rita", T0, PlayerRank(rita, "default", null))
        every { addresses.sharing(rita, 20) } returns accounts.mapIndexed { i, uuid -> Sharing(uuid, "Alt$i", T0) }
        every { notes.list(rita, any()) } returns emptyList()
        every { cases.list(any(), null, any()) } returns emptyList()

        service.getPunishments(of("Rita"), response)

        val answer = slot<GetPunishmentsResponse>()
        verify { response.onNext(capture(answer)) }
        answer.captured.result.secondAccountsList
            .map { it.playerName } shouldBe
            listOf("Alt6", "Alt0", "Alt1", "Alt2", "Alt3")
    }

    @Test
    fun `nobody has a history who was never here`() {
        service.getPunishments(of("Rita"), response)

        verify { response.onError(match { Status.fromThrowable(it).code == Status.Code.NOT_FOUND }) }
    }

    private fun case(about: UUID) =
        Case(
            UUID.randomUUID(),
            number = 12,
            T0,
            about,
            "Rita",
            holder = null,
            takenAt = null,
            closing = null,
            reports = 1,
            reasons = listOf("Cheating"),
            version = 0,
        )

    private fun of(
        name: String,
        asking: UUID? = null,
    ): GetPunishmentsRequest =
        GetPunishmentsRequest
            .newBuilder()
            .apply { requestBuilder.setPlayerName(name).setActingPlayerUuid(asking?.toString().orEmpty()) }
            .build()
}
