package io.ogwars.cloud.controller.cases

import io.ogwars.cloud.contracts.events.v1.CaseFreed
import io.ogwars.cloud.controller.config.CaseProperties
import io.ogwars.cloud.controller.leader.LeaderLoop
import io.ogwars.cloud.controller.leader.forEachGuarded
import io.ogwars.cloud.domain.audit.ActorType
import io.ogwars.cloud.domain.moderation.CaseHolder
import io.ogwars.cloud.domain.store.CaseStore
import io.ogwars.cloud.domain.store.SessionStore
import io.ogwars.cloud.domain.store.StaleUpdateException
import io.ogwars.cloud.domain.store.UserPresence
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.util.UUID

/** Cases whose moderator is away from the network and the dashboard for a while are free again (D-0363). */
@Component
class CaseHoldersLoop(
    private val cases: CaseStore,
    private val sessions: SessionStore,
    private val presence: UserPresence,
    private val events: CaseEvents,
    private val clock: Clock,
    private val properties: CaseProperties,
) : LeaderLoop {
    private val log = LoggerFactory.getLogger(javaClass)

    override val name = "case-holders"
    override val interval: Duration = Duration.ofSeconds(30)

    override fun runOnce() {
        val now = clock.instant()
        val (around, away) = cases.held().partition { held -> held.case.holder?.let(::isAround) == true }
        cases.holdersSeen(around.map { it.case.id }, now)
        away.filter { it.seenAt.isBefore(now.minus(properties.holderAwayAfter)) }.forEachGuarded(
            { held, e -> log.error("Freeing case #{} failed; the next run tries again", held.case.number, e) },
        ) { (case) ->
            try {
                val freed = cases.hold(case.id, case.version, holder = null, now)
                log.info("Freed case #{}, whose moderator was away", case.number)
                events.changed(freed) { setFreed(CaseFreed.getDefaultInstance()) }
            } catch (_: StaleUpdateException) {
                log.debug("Case #{} changed meanwhile, so somebody works on it", case.number)
            }
        }
    }

    private fun isAround(holder: CaseHolder): Boolean {
        val player = holder.player
        // Whoever took it in game may go on with it at the dashboard.
        if (player != null && (sessions.get(player) != null || presence.isAround(player))) return true
        val who = holder.who.actor
        return who.type == ActorType.USER && presence.isAround(UUID.fromString(who.id))
    }
}
