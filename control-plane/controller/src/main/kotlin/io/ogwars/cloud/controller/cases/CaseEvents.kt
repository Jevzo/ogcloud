package io.ogwars.cloud.controller.cases

import io.ogwars.cloud.contracts.events.v1.CaseChanged
import io.ogwars.cloud.controller.CONTROLLER
import io.ogwars.cloud.domain.moderation.Case
import io.ogwars.cloud.livestate.toChanged
import io.ogwars.cloud.messaging.EventMetadataFactory
import io.ogwars.cloud.messaging.EventPublisher
import io.ogwars.cloud.messaging.KafkaTopics
import org.springframework.stereotype.Component

/** Tells of what the controller itself does to a case. Lost ones cost a message in the chat; pages read cases again. */
@Component
class CaseEvents(
    private val publisher: EventPublisher,
    private val metadata: EventMetadataFactory,
) {
    fun changed(
        case: Case,
        news: CaseChanged.Builder.() -> Unit = {},
    ) {
        publisher.publish(
            KafkaTopics.CASE_CHANGED,
            case.id.toString(),
            case.toChanged(metadata.create(CONTROLLER), news),
        )
    }
}
