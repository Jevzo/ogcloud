package io.ogwars.cloud.api.auth.mfa

import io.ogwars.cloud.api.auth.AUTH_UPKEEP_MINUTES
import io.ogwars.cloud.domain.store.LockManager
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.SmartInitializingSingleton
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * Moves stored authenticators to the key in use, so that the one before it can go (D-0330). It repeats, since pods of
 * the rollout that changed the key still store new authenticators under the old one.
 */
@Component
class TotpKeyRotation(
    private val totp: TotpService,
    private val locks: LockManager,
) : SmartInitializingSingleton {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Refuses to start without a key authenticators still need: their owners could not sign in. */
    override fun afterSingletonsInstantiated() {
        val missing = totp.missingKeys()
        check(missing.isEmpty()) { "Authenticators are still stored under ${missing.sorted()}: put these keys back" }
    }

    @Scheduled(fixedDelay = AUTH_UPKEEP_MINUTES, timeUnit = TimeUnit.MINUTES)
    fun run() {
        locks.tryAcquire(LOCK, LEASE)?.use {
            val moved = totp.resealUnderActiveKey()
            if (moved > 0) log.info("Moved {} authenticators to the key in use", moved)
        }
    }

    private companion object {
        const val LOCK = "totp-key-rotation"
        val LEASE: Duration = Duration.ofMinutes(5)
    }
}
