package io.ogwars.cloud.api.ingame

import io.ogwars.cloud.api.events.Commands
import io.ogwars.cloud.api.web.RefusedException
import io.ogwars.cloud.contracts.NodeErrors
import io.ogwars.cloud.contracts.events.v1.AdminOutcome
import io.ogwars.cloud.contracts.events.v1.EventMetadata
import io.ogwars.cloud.messaging.actor
import org.springframework.stereotype.Component
import java.util.UUID

/** What came of a request; it may name its subject better than the request did. */
typealias Outcome = AdminOutcome.Builder.() -> Unit

/** Whoever asks in game waits for an answer, so they hear a refusal too (D-0364). */
@Component
class InGameAnswers(
    private val commands: Commands,
) {
    fun answer(
        event: EventMetadata,
        subjectName: String,
        act: () -> Outcome,
    ) {
        val outcome: Outcome =
            try {
                act()
            } catch (e: RefusedException) {
                { setRefused(e.code) }
            } catch (_: IllegalArgumentException) {
                { setRefused(NodeErrors.INVALID) }
            }
        commands.adminOutcome(UUID.fromString(event.actor().id), subjectName, outcome)
    }
}
