package io.ogwars.cloud.controller.cases

import io.ogwars.cloud.controller.leader.LeaderLoop
import io.ogwars.cloud.controller.leader.forEachGuarded
import io.ogwars.cloud.domain.moderation.ChatLine
import io.ogwars.cloud.domain.store.CaseStore
import io.ogwars.cloud.domain.store.ChatMemory
import io.ogwars.cloud.domain.store.ChatWanted
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration

/**
 * Copies what was written before a report into its case (D-0365). It waits a moment, since the last lines take one from
 * the proxy to the memory, while reports take another way, and looks once more after a minute.
 */
@Component
class ReportChatLoop(
    private val cases: CaseStore,
    private val memory: ChatMemory,
    private val events: CaseEvents,
    private val clock: Clock,
) : LeaderLoop {
    private val log = LoggerFactory.getLogger(javaClass)

    override val name = "report-chat"
    override val interval: Duration = Duration.ofSeconds(2)

    override fun runOnce() {
        val now = clock.instant()
        cases.reportsWithoutChat(now.minus(SETTLE)).forEachGuarded(
            { report, e -> log.error("Adding the chat to case {} failed; the next run tries again", report.caseId, e) },
        ) { report ->
            cases.addChat(report, chatFor(report), now)
            cases.find(report.caseId)?.let(events::changed)
        }
    }

    private fun chatFor(report: ChatWanted): List<ChatLine> {
        val until = report.reportedAt.plus(CLOCKS_APART)
        val public = memory.aroundPlayer(report.playerUuid, report.serverId, until)
        val newest = public.size - MOST_LINES
        val private = report.reporterName?.let { memory.between(it, report.playerName, until) }.orEmpty()
        return public.filterIndexed { index, line -> index >= newest || line.playerUuid == report.playerUuid } + private
    }

    private companion object {
        val SETTLE: Duration = Duration.ofSeconds(5)

        /** The last line before a report must not be missed because a proxy's clock is a little ahead. */
        val CLOCKS_APART: Duration = Duration.ofSeconds(2)

        /** Of what others wrote; more than anybody reads for one report. */
        const val MOST_LINES = 500
    }
}
