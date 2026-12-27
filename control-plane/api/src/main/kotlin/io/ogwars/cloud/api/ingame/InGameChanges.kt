package io.ogwars.cloud.api.ingame

import io.ogwars.cloud.messaging.NonRetryableEventException

/**
 * Applies or records what an in-game admin did (D-0129, D-0132, D-0352). The gateway already checked the admin; what the
 * API refuses, e.g. for a malformed id or a missing group, can never succeed, so it is given up without retries.
 */
inline fun applyOrRefuse(
    eventId: String,
    apply: () -> Unit,
) {
    try {
        apply()
    } catch (e: IllegalArgumentException) {
        throw NonRetryableEventException("In-game change $eventId refused: ${e.message}", e)
    } catch (e: NoSuchElementException) {
        throw NonRetryableEventException("In-game change $eventId refused: ${e.message}", e)
    }
}
