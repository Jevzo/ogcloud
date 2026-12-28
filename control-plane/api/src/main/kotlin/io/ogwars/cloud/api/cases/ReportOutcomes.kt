package io.ogwars.cloud.api.cases

import io.ogwars.cloud.api.events.Commands
import io.ogwars.cloud.contracts.events.v1.PlayerActivity
import io.ogwars.cloud.domain.moderation.Case
import io.ogwars.cloud.domain.store.CaseStore
import io.ogwars.cloud.domain.store.SessionStore
import io.ogwars.cloud.livestate.toProto
import io.ogwars.cloud.messaging.KafkaComponents
import io.ogwars.cloud.messaging.KafkaTopics
import io.ogwars.cloud.messaging.ListenerContainers
import io.ogwars.cloud.messaging.PublishException
import io.ogwars.cloud.messaging.protobufContainer
import io.ogwars.cloud.messaging.toUuid
import org.slf4j.LoggerFactory
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.stereotype.Component
import java.time.Clock
import java.util.UUID

/** Tells reporters how their cases ended: at once, or as soon as they are on a server the next time (D-0363). */
@Component
class ReportOutcomes(
    components: KafkaComponents,
    template: KafkaTemplate<String, ByteArray>,
    private val cases: CaseStore,
    private val sessions: SessionStore,
    private val commands: Commands,
    private val clock: Clock,
) : ListenerContainers() {
    private val log = LoggerFactory.getLogger(javaClass)

    override val containers =
        listOf(
            components
                .listenerContainerFactory(GROUP, template)
                .protobufContainer(KafkaTopics.PLAYER_ACTIVITY, PlayerActivity.parser(), ::handle),
        )

    private fun handle(activity: PlayerActivity) {
        // Their first server; before that they have no chat to read it in.
        if (activity.hasSwitched() && activity.switched.fromServerId.isEmpty()) {
            tell(activity.playerUuid.toUuid("player_uuid"))
        }
    }

    fun tellOnline(closed: Case) {
        val reporters = cases.reports(closed.id).mapNotNull { it.reporterUuid }.distinct()
        try {
            reporters.forEach(::tell)
        } catch (e: PublishException) {
            // The case is closed all the same, and they are told the next time they join.
            log.warn("Could not tell the reporters of case #{} how it ended", closed.number, e)
        }
    }

    private fun tell(reporter: UUID) {
        // Without a session nobody shows it to them, so it waits for the next time.
        if (sessions.get(reporter) == null) return
        val untold = cases.untold(reporter)
        // Several reasons for the same player were one case.
        untold.distinctBy { it.playerName to it.outcome }.forEach { report ->
            commands.adminOutcome(reporter, report.playerName) { setReportClosed(report.outcome.toProto()) }
        }
        cases.told(untold.map { it.reportId }, clock.instant())
    }

    private companion object {
        const val GROUP = "ogcloud-api-report-outcomes"
    }
}
