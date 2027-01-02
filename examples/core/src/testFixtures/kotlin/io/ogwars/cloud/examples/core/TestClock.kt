package io.ogwars.cloud.examples.core

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** A clock that only moves when a test says so. */
class TestClock(
    private var now: Instant = Instant.parse("2026-12-24T18:00:00Z"),
) : Clock() {
    fun pass(time: Duration) {
        now += time
    }

    override fun instant(): Instant = now

    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = this
}
