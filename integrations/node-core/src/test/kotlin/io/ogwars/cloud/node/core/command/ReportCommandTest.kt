package io.ogwars.cloud.node.core.command

import io.ogwars.cloud.contracts.NodeErrors
import io.ogwars.cloud.contracts.events.v1.NetworkSettingsUpdated
import io.ogwars.cloud.contracts.node.v1.AdminRequestResult
import io.ogwars.cloud.contracts.node.v1.PlayerReport
import io.ogwars.cloud.contracts.node.v1.SessionRequest
import io.ogwars.cloud.node.client.SessionListener
import io.ogwars.cloud.node.core.moderation.ChatWatch
import io.ogwars.cloud.node.core.moderation.MuteGuard
import io.ogwars.cloud.node.core.runtime.FakeSession
import io.ogwars.cloud.node.core.runtime.OnlinePlayer
import io.ogwars.cloud.node.core.state.NetworkState
import io.ogwars.cloud.node.core.text.Messages
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import java.time.Clock
import java.util.UUID

class ReportCommandTest {
    private val network = NetworkState()
    private val session = FakeSession(mockk<SessionListener>())
    private val steve = OnlinePlayer(UUID.randomUUID(), "Steve", "l-1")
    private val nobodyMuted = mockk<MuteGuard> { every { refusal(any()) } returns null }
    private val chat =
        ChatWatch(nobodyMuted, network, Clock.systemUTC()) {
            session.send(SessionRequest.newBuilder().setChat(it).build())
        }
    private val command = ReportCommand(Messages.load(), session, network, chat) { listOf(steve) }
    private val rita = RecordingSender()

    init {
        configure("Cheating", "Bad name")
    }

    private fun configure(vararg reasons: String) {
        val settings = NetworkSettingsUpdated.newBuilder().addAllReportReasons(reasons.toList()).setKeepsChat(true)
        network.update(settings.setVersion(network.settings.version + 1).build())
    }

    private fun run(line: String) = command.execute(rita, line.split(" ").filter { it.isNotEmpty() })

    @Test
    fun `a report names a configured reason, however it is typed, and takes the last lines along`() {
        chat.said(steve, "ez noob")

        run("Steve bad NAME")

        val report = PlayerReport.newBuilder().setPlayerName("Steve").setReason("Bad name")
        session.sent
            .single()
            .chat.linesList
            .map { it.said.text } shouldContainExactly listOf("ez noob")
        session.adminRequests.map { it.actingPlayerUuid to it.report } shouldContainExactly
            listOf(rita.player.toString() to report.build())
        rita.replies shouldContainExactly listOf("Reporting Steve...")
    }

    @Test
    fun `without one of the reasons they are listed to click, since nobody makes up their own`() {
        run("Steve")
        run("Steve he is mean")

        rita.replies shouldContainExactly List(2) { "Report Steve for:" }
        rita.clicks.take(2) shouldContainExactly
            listOf("- Cheating" to "/report Steve Cheating", "- Bad name" to "/report Steve Bad name")
        session.adminRequests shouldBe emptyList()
    }

    @Test
    fun `what cannot be a report is told at once, and the gateway's refusal too`() {
        val console = RecordingSender(player = null)
        command.execute(console, listOf("Steve", "Cheating"))
        run("")
        run("@a Cheating")
        session.adminResult = AdminRequestResult.newBuilder().setError(NodeErrors.UNAVAILABLE).build()
        run("Steve Cheating")

        console.replies shouldContainExactly listOf("Only players can do that.")
        rita.replies shouldContainExactly
            listOf(
                "Usage: /report <player>",
                "Nobody called '@a' was ever here.",
                "Failed: OgCloud is unavailable, try again",
            )
    }

    @Test
    fun `names and reasons are completed, a reason word by word`() {
        fun complete(line: String) = command.complete(rita, line.split(" "))

        complete("st") shouldContainExactly listOf("Steve")
        complete("Steve ") shouldContainExactly listOf("Bad name", "Cheating")
        complete("Steve bad n") shouldContainExactly listOf("name")
        complete("Steve Cheating ") shouldBe emptyList()
    }

    @Test
    fun `without reasons the command is not OgCloud's`() {
        command.isOffered shouldBe true
        configure()
        command.isOffered shouldBe false
    }
}
