package io.ogwars.cloud.controller.lifecycle

import io.ogwars.cloud.domain.crashloop.CrashLoopPolicy
import io.ogwars.cloud.domain.crashloop.CrashLoopStatus
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.store.CrashFailureStore
import io.ogwars.cloud.domain.store.StartFailure
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.util.UUID

/** Slows down, then pauses, groups whose servers keep failing before they run (D-0069 latch). */
@Component
class CrashLoopBreaker(
    private val failures: CrashFailureStore,
    private val policy: CrashLoopPolicy,
    private val events: ServerEvents,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun recordFailure(
        groupId: GroupId,
        serverId: UUID,
        reason: String,
    ) {
        failures.record(groupId, serverId, StartFailure(clock.instant(), reason), policy.window)
        status(groupId)
    }

    /** A server of the group runs, so its failures before were no crash loop. */
    fun started(groupId: GroupId) = failures.forget(groupId)

    /** The group's state; reaching the threshold latches the pause and raises an alert once. */
    fun status(groupId: GroupId): CrashLoopStatus {
        val recent = failures.failures(groupId)
        val status = policy.status(recent, failures.isPaused(groupId), clock.instant())
        if (status != CrashLoopStatus.PauseNow) return status
        failures.pause(groupId)
        log.warn("Group {} paused after {} failed starts", groupId, recent.size)
        events.crashLoopPaused(groupId, recent.size)
        return CrashLoopStatus.Paused
    }
}
