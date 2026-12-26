package io.ogwars.cloud.api.web

import io.ogwars.cloud.domain.common.sha256Hex
import io.ogwars.cloud.domain.store.OneTimeKind
import io.ogwars.cloud.domain.store.OneTimeStore
import io.ogwars.cloud.service.SecretGenerator
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant

data class Ticket(
    val ticket: String,
    val expiresAt: Instant,
)

/**
 * Single-use tickets for what a browser opens by itself, without an API call's headers: the event stream (D-0105) and
 * downloads (D-0331). Valkey keeps only their hashes.
 */
@Component
class Tickets(
    private val store: OneTimeStore,
    private val secrets: SecretGenerator,
    private val clock: Clock,
) {
    fun issue(
        kind: OneTimeKind,
        value: String,
    ): Ticket {
        val ticket = secrets.next()
        store.put(kind, sha256Hex(ticket), value, LIFETIME)
        return Ticket(ticket, clock.instant().plus(LIFETIME))
    }

    /** What the ticket was issued with, or null once used or expired. */
    fun redeem(
        kind: OneTimeKind,
        ticket: String,
    ): String? = store.take(kind, sha256Hex(ticket))

    private companion object {
        val LIFETIME: Duration = Duration.ofSeconds(30)
    }
}
