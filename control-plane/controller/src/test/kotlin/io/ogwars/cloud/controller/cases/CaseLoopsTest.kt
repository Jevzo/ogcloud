package io.ogwars.cloud.controller.cases

import io.ogwars.cloud.contracts.events.v1.CaseChanged
import io.ogwars.cloud.contracts.internal.v1.ListCasesRequest
import io.ogwars.cloud.contracts.internal.v1.ListCasesResponse
import io.ogwars.cloud.controller.TestValkey
import io.ogwars.cloud.controller.config.CaseProperties
import io.ogwars.cloud.controller.lifecycle.MutableClock
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.audit.ActorType
import io.ogwars.cloud.domain.moderation.Case
import io.ogwars.cloud.domain.moderation.CaseHolder
import io.ogwars.cloud.domain.moderation.ChatLine
import io.ogwars.cloud.domain.punishment.Moderator
import io.ogwars.cloud.domain.server.T0
import io.ogwars.cloud.domain.session.PlayerSession
import io.ogwars.cloud.domain.store.CaseStore
import io.ogwars.cloud.domain.store.ChatWanted
import io.ogwars.cloud.domain.store.Held
import io.ogwars.cloud.domain.store.StaleUpdateException
import io.ogwars.cloud.livestate.ValkeyChatMemory
import io.ogwars.cloud.livestate.ValkeySessionStore
import io.ogwars.cloud.livestate.ValkeyUserPresence
import io.ogwars.cloud.messaging.EventMetadataFactory
import io.ogwars.cloud.messaging.EventPublisher
import io.ogwars.cloud.messaging.KafkaTopics
import io.grpc.stub.StreamObserver
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CompletableFuture

/** What the controller does with cases while nobody asks for it (D-0363, D-0365). */
class CaseLoopsTest {
    private val clock = MutableClock(T0)
    private val cases = mockk<CaseStore>(relaxed = true)
    private val sessions = ValkeySessionStore(TestValkey.connection)
    private val memory = ValkeyChatMemory(TestValkey.connection)
    private val presence = ValkeyUserPresence(TestValkey.connection)
    private val published = mutableListOf<CaseChanged>()
    private val publisher =
        mockk<EventPublisher> {
            every { publish(KafkaTopics.CASE_CHANGED, any(), any()) } answers {
                published += thirdArg<CaseChanged>()
                CompletableFuture.completedFuture(Unit)
            }
        }
    private val events = CaseEvents(publisher, EventMetadataFactory(clock, UUID::randomUUID, "test"))
    private val steve = UUID.randomUUID()
    private val case = case(number = 12)

    @Test
    fun `a report's case gets what the reported player wrote and what stood around it`() {
        val loop = ReportChatLoop(cases, memory, events, clock)
        val (left, now) = List(2) { UUID.randomUUID() }
        val names = "Steve${steve.toString().take(6)}" to "Rita${steve.toString().take(6)}"
        val shout = line(steve, names.first, "First", at = 0)
        val crowd = List(600) { line(UUID.randomUUID(), "Alex", "Hi $it", at = 1L + it) }
        val after = line(UUID.randomUUID(), "Alex", "Gone already", at = 700)
        val whisper = line(steve, names.first, "Psst", at = 701, to = names.second)
        val tooLate = listOf(null, names.second).map { line(steve, names.first, "Sorry", at = 798, to = it) }
        memory.remember(left, listOf(shout) + crowd, T0)
        memory.remember(now, listOf(after, whisper) + tooLate, T0)
        val reportedAt = T0.minusSeconds(5)
        val wanted =
            ChatWanted(UUID.randomUUID(), case.id, reportedAt, steve, names.first, serverId = now, names.second)
        every { cases.reportsWithoutChat(T0.minusSeconds(5)) } returns listOf(wanted)
        every { cases.find(case.id) } returns case

        loop.runOnce()

        val added = slot<Collection<ChatLine>>()
        verify { cases.addChat(wanted, capture(added), T0) }
        added.captured.map { it.text } shouldContainExactly
            listOf("First") + (101..599).map { "Hi $it" } + listOf("Gone already", "Psst")
        published.map { it.number to it.newsCase } shouldContainExactly
            listOf(12L to CaseChanged.NewsCase.NEWS_NOT_SET)
    }

    @Test
    fun `a case whose moderator is away for a quarter of an hour is free again`() {
        val loop = CaseHoldersLoop(cases, sessions, presence, events, clock, CaseProperties())
        val (playing, atDashboard, nowAtDashboard) = List(3) { UUID.randomUUID() }
        online(playing)
        listOf(atDashboard, nowAtDashboard).forEach(presence::seen)
        val long = T0.minus(Duration.ofMinutes(16))
        val inGame = held(ActorType.PLAYER, playing, player = playing) to long
        val linked = held(ActorType.USER, UUID.randomUUID(), player = playing) to long
        val working = held(ActorType.USER, atDashboard) to long
        val movedOn = held(ActorType.PLAYER, nowAtDashboard, player = nowAtDashboard) to long
        val justLeft = held(ActorType.USER, UUID.randomUUID()) to T0.minus(Duration.ofMinutes(14))
        val away = held(ActorType.PLAYER, UUID.randomUUID()).copy(number = 7) to long
        val takenOver = held(ActorType.PLAYER, UUID.randomUUID()) to long
        every { cases.held() } returns
            listOf(inGame, linked, working, movedOn, justLeft, takenOver, away).map { (case, seen) -> Held(case, seen) }
        every { cases.hold(takenOver.first.id, any(), null, T0) } throws StaleUpdateException("Taken over")
        every { cases.hold(away.first.id, away.first.version, null, T0) } returns away.first.copy(holder = null)

        loop.runOnce()

        verify { cases.holdersSeen(listOf(inGame, linked, working, movedOn).map { it.first.id }, T0) }
        verify(exactly = 2) { cases.hold(any(), any(), any(), any()) }
        published.map { it.number to it.newsCase } shouldContainExactly listOf(7L to CaseChanged.NewsCase.FREED)
    }

    @Test
    fun `a moderator in game reads their own cases first and what waits after them`() {
        val asking = UUID.randomUUID()
        val open = (1L..9L).map { case(number = it) }
        val others = held(ActorType.PLAYER, UUID.randomUUID()).copy(number = 10)
        val own = held(ActorType.USER, UUID.randomUUID(), player = asking).copy(number = 11)
        every { cases.list(match { it.notAbout == asking }, null, any()) } returns listOf(own, others) + open.reversed()
        val response = mockk<StreamObserver<ListCasesResponse>>(relaxed = true)
        val request = ListCasesRequest.newBuilder().apply { requestBuilder.setActingPlayerUuid(asking.toString()) }

        CaseGrpcService(cases).listCases(request.build(), response)

        val answer = slot<ListCasesResponse>()
        verify { response.onNext(capture(answer)) }
        answer.captured.result.casesList
            .map { it.number } shouldContainExactly listOf(11L) + (1L..9L)
        answer.captured.result.more shouldBe 1
        published.shouldBeEmpty()
    }

    private fun online(player: UUID) =
        sessions.put(PlayerSession(player, "Somebody", UUID.randomUUID(), null, "default", 0, T0))

    private fun line(
        player: UUID,
        name: String,
        text: String,
        at: Long,
        to: String? = null,
    ) = ChatLine(UUID.randomUUID(), player, name, "lobby-1", to, text, T0.minusSeconds(800).plusSeconds(at))

    private fun held(
        type: ActorType,
        id: UUID,
        player: UUID? = null,
    ) = case(number = 1, CaseHolder(Moderator(Actor(type, id.toString()), "Rita"), player))

    private fun case(
        number: Long,
        holder: CaseHolder? = null,
    ) = Case(
        UUID.randomUUID(),
        number,
        T0,
        steve,
        "Steve",
        holder,
        holder?.let { T0 },
        closing = null,
        reports = 1,
        reasons = listOf("Cheating"),
        version = 3,
    )
}
