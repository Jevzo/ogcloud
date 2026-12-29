package io.ogwars.cloud.api.events

import io.ogwars.cloud.api.web.Tickets
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.audit.ActorType
import io.ogwars.cloud.domain.store.OneTimeKind
import io.ogwars.cloud.domain.store.OneTimeStore
import io.ogwars.cloud.service.SecretGenerator
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/** A stream lasts as long as the access token it was opened with (D-0330). */
class EventTicketsTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-25T12:00:00Z"), ZoneOffset.UTC)
    private val tickets = EventTickets(Tickets(InMemoryOneTimeStore(), SecretGenerator { "secret" }, clock), clock)
    private val caller = Actor(ActorType.USER, "0192")

    @Test
    fun `the stream gets what is left of the token, and 5 minutes at most`() {
        redeemed(expiresIn = Duration.ofSeconds(90)) shouldBe
            StreamGrant(caller, setOf("servers:read", "logs:read"), Duration.ofSeconds(90))
        redeemed(expiresIn = Duration.ofHours(1))?.lifetime shouldBe Duration.ofMinutes(5)
    }

    @Test
    fun `a token that ended meanwhile opens nothing`() {
        redeemed(expiresIn = Duration.ZERO) shouldBe null
    }

    @Test
    fun `a caller without permissions has none on the stream either`() {
        val ticket = tickets.issue(caller, emptySet(), clock.instant().plusSeconds(60)).ticket

        tickets.redeem(ticket)?.permissions shouldBe emptySet()
    }

    private fun redeemed(expiresIn: Duration): StreamGrant? =
        tickets.redeem(
            tickets.issue(caller, setOf("servers:read", "logs:read"), clock.instant().plus(expiresIn)).ticket,
        )

    private class InMemoryOneTimeStore : OneTimeStore {
        private val values = mutableMapOf<Pair<OneTimeKind, String>, String>()

        override fun put(
            kind: OneTimeKind,
            id: String,
            value: String,
            ttl: Duration,
        ) {
            values[kind to id] = value
        }

        override fun take(
            kind: OneTimeKind,
            id: String,
        ): String? = values.remove(kind to id)

        override fun read(
            kind: OneTimeKind,
            id: String,
        ): String? = values[kind to id]
    }
}
