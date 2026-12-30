package io.ogwars.cloud.livestate

import io.ogwars.cloud.domain.common.IdGenerator
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.problem.PlatformProblem
import io.ogwars.cloud.domain.problem.StandingProblem
import io.ogwars.cloud.domain.session.OnlineFilter
import io.ogwars.cloud.domain.session.PlayerSession
import io.ogwars.cloud.domain.store.OneTimeKind
import io.ogwars.cloud.domain.store.RateDecision
import io.ogwars.cloud.domain.store.RateLimit
import io.ogwars.cloud.domain.store.ReadModelKind
import io.ogwars.cloud.domain.store.RotatedToken
import io.ogwars.cloud.domain.store.StartFailure
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.longs.shouldBeInRange
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

class ValkeySessionAndCoordinationTest : ValkeyTest() {
    private val sessions by lazy { ValkeySessionStore(valkey) }
    private val counter = AtomicLong()
    private val locks by lazy { ValkeyLockManager(valkey, IdGenerator { UUID(0, counter.incrementAndGet()) }) }
    private val alice = UUID(1, 1)
    private val bob = UUID(1, 2)

    private fun session(
        uuid: UUID,
        name: String,
    ) = PlayerSession(
        uuid,
        name,
        proxyId = UUID(2, 1),
        serverId = null,
        permissionGroupId = "default",
        rankVersion = 0,
        connectedAt = NOW,
    )

    @Test
    fun `a session is read as it was written`() {
        val full =
            session(alice, "Alice").copy(
                serverId = UUID(3, 1),
                rankVersion = 7,
                serverSince = NOW.plusSeconds(1),
                replacedProxyIds = setOf(UUID(2, 2), UUID(2, 3)),
            )

        sessions.put(full)

        sessions.get(alice)?.value shouldBe full
    }

    @Test
    fun `sessions are found by uuid and by name, case-insensitively`() {
        sessions.put(session(alice, "Alice"))

        sessions.get(alice)?.value?.playerName shouldBe "Alice"
        sessions.findByName("ALICE")?.value?.playerUuid shouldBe alice
        sessions.onlinePlayers() shouldContainExactly setOf(alice)
    }

    @Test
    fun `a create-only write never replaces a session`() {
        sessions.createIfAbsent(session(alice, "Alice")) shouldBe true
        sessions.createIfAbsent(session(alice, "Alice").copy(proxyId = UUID(2, 2))) shouldBe false

        sessions.get(alice)?.value?.proxyId shouldBe UUID(2, 1)
        sessions.findByName("alice")?.value?.playerUuid shouldBe alice
    }

    @Test
    fun `session updates use compare-and-set`() {
        sessions.put(session(alice, "Alice"))
        val current = sessions.get(alice).shouldNotBeNull()

        val switched = current.value.copy(serverId = UUID(3, 1), serverSince = NOW)
        sessions.compareAndSet(current.revision, switched) shouldBe true
        sessions.compareAndSet(current.revision, current.value.copy(serverId = UUID(3, 2))) shouldBe false
        sessions.get(alice)?.value shouldBe switched
    }

    @Test
    fun `a change keeps the player's name alive as long as the session`() {
        sessions.put(session(alice, "Alice"))
        valkey.sync().pexpire(ValkeyKeys.sessionName("Alice"), 1_000)
        val current = sessions.get(alice).shouldNotBeNull()

        sessions.compareAndSet(current.revision, current.value.copy(serverId = UUID(3, 1))) shouldBe true

        valkey.sync().ttl(ValkeyKeys.sessionName("Alice")) shouldBeInRange 60L..ValkeyKeys.SESSION_TTL.seconds
    }

    private fun damageSession(player: UUID) {
        valkey.sync().hset(ValkeyKeys.session(player), ValkeyKeys.FIELD_DATA, byteArrayOf(0x0a, 0x7f, 0x01))
    }

    @Test
    fun `an unreadable session is skipped instead of breaking the list`() {
        listOf(session(alice, "Alice"), session(bob, "Bob")).forEach(sessions::put)
        damageSession(alice)

        sessions.listOnline(after = null, limit = 10).map { it.playerUuid } shouldContainExactly listOf(bob)
    }

    @Test
    fun `an unreadable session counts as none and makes room for a new one`() {
        sessions.put(session(alice, "Alice"))
        damageSession(alice)

        sessions.get(alice) shouldBe null
        sessions.onlinePlayers() shouldBe emptySet()
        sessions.createIfAbsent(session(alice, "Alice")) shouldBe true
        damageSession(alice)
        sessions.createIfAbsent(session(alice, "Alice")) shouldBe false
        sessions.put(session(alice, "Alice")) shouldBe null
        sessions.get(alice)?.value shouldBe session(alice, "Alice")
    }

    @Test
    fun `a session that came back while the index was cleaned stays in it`() {
        sessions.put(session(alice, "Alice"))

        valkey.prune(ValkeyKeys.ONLINE_PLAYERS, listOf(alice, bob), ValkeyKeys::session)

        sessions.onlinePlayers() shouldContainExactly setOf(alice)
    }

    @Test
    fun `removing a session keeps a name now used by someone else`() {
        sessions.put(session(alice, "Steve"))
        val alicesSession = sessions.get(alice).shouldNotBeNull()
        sessions.put(session(bob, "Steve"))

        sessions.remove(alicesSession) shouldBe true

        sessions.findByName("steve")?.value?.playerUuid shouldBe bob
        sessions.onlinePlayers() shouldContainExactly setOf(bob)
    }

    @Test
    fun `a late disconnect from the old proxy keeps the reconnected session`() {
        sessions.put(session(alice, "Alice")) shouldBe null
        val onOldProxy = sessions.get(alice).shouldNotBeNull()
        sessions.put(session(alice, "Alice").copy(proxyId = UUID(2, 2))) shouldBe session(alice, "Alice")

        sessions.remove(onOldProxy) shouldBe false

        sessions.get(alice)?.value?.proxyId shouldBe UUID(2, 2)
        sessions.onlinePlayers() shouldContainExactly setOf(alice)
    }

    @Test
    fun `players whose session expired are pruned from the online set`() {
        sessions.put(session(alice, "Alice"))
        valkey.sync().del(ValkeyKeys.session(alice))

        sessions.onlinePlayers() shouldBe emptySet()
        valkey.sync().smembers(ValkeyKeys.ONLINE_PLAYERS) shouldBe emptySet()
    }

    @Test
    fun `online players are listed in pages by uuid, skipping expired sessions`() {
        val carol = UUID(1, 3)
        listOf(session(alice, "Alice"), session(bob, "Bob"), session(carol, "Carol")).forEach(sessions::put)
        valkey.sync().del(ValkeyKeys.session(bob))

        sessions.listOnline(after = null, limit = 2).map { it.playerUuid } shouldContainExactly listOf(alice, carol)
        sessions.listOnline(after = alice, limit = 2).map { it.playerUuid } shouldContainExactly listOf(carol)
    }

    @Test
    fun `the sessions of several players are read at once, without those who are offline`() {
        sessions.put(session(alice, "Alice"))

        sessions.findAll(listOf(alice, bob)).mapValues { it.value.playerName } shouldBe mapOf(alice to "Alice")
        sessions.findAll(emptyList()) shouldBe emptyMap()
    }

    @Test
    fun `online players are found by a name prefix, ignoring case, in pages`() {
        val alfred = UUID(1, 4)
        listOf(session(alice, "Alice"), session(bob, "Bob"), session(alfred, "Alfred")).forEach(sessions::put)

        sessions
            .listOnline(
                after = null,
                limit = 1,
                OnlineFilter(namePrefix = "AL"),
            ).map { it.playerUuid } shouldContainExactly
            listOf(alice)
        sessions.listOnline(after = alice, limit = 1, OnlineFilter(namePrefix = "al")).map {
            it.playerUuid
        } shouldContainExactly
            listOf(alfred)
        sessions.listOnline(after = null, limit = 10, OnlineFilter(namePrefix = "z")).shouldBeEmpty()
    }

    @Test
    fun `online players are found by their server, in pages`() {
        val lobby = UUID(3, 1)
        val alfred = UUID(1, 4)
        listOf(
            session(alice, "Alice").copy(serverId = lobby),
            session(bob, "Bob"),
            session(alfred, "Alfred").copy(serverId = lobby),
        ).forEach(sessions::put)

        sessions
            .listOnline(
                after = null,
                limit = 1,
                OnlineFilter(serverId = lobby),
            ).map { it.playerUuid } shouldContainExactly
            listOf(alice)
        sessions
            .listOnline(
                after = alice,
                limit = 1,
                OnlineFilter(serverId = lobby),
            ).map { it.playerUuid } shouldContainExactly
            listOf(alfred)
    }

    @Test
    fun `a lock has one holder and only that holder releases it`() {
        val first = locks.tryAcquire("network-restart", Duration.ofSeconds(30)).shouldNotBeNull()
        locks.tryAcquire("network-restart", Duration.ofSeconds(30)) shouldBe null

        // The first lease runs out and someone else takes over; the old holder must not release it.
        valkey.sync().del(ValkeyKeys.lock("network-restart"))
        val second = locks.tryAcquire("network-restart", Duration.ofSeconds(30)).shouldNotBeNull()
        first.close()

        locks.tryAcquire("network-restart", Duration.ofSeconds(30)) shouldBe null
        second.close()
        locks.tryAcquire("network-restart", Duration.ofSeconds(30)).shouldNotBeNull()
    }

    @Test
    fun `an unsaved world is remembered until it is saved, and each server's end is new once`() {
        val unsaved = ValkeyUnsavedWorldStore(valkey)
        val smp = GroupId("smp")
        unsaved.isMarked(smp) shouldBe false

        unsaved.mark(smp, UUID(5, 1)) shouldBe true
        unsaved.mark(smp, UUID(5, 1)) shouldBe false
        unsaved.mark(smp, UUID(5, 2)) shouldBe true
        unsaved.isMarked(smp) shouldBe true
        valkey.sync().pttl(ValkeyKeys.unsavedWorld(smp)) shouldBe -1L

        unsaved.clear(smp)
        unsaved.isMarked(smp) shouldBe false
    }

    @Test
    fun `a problem keeps its beginning while it is reported, and expires`() {
        val problems = ValkeyProblemStore(valkey)
        problems.standing() shouldBe emptyList()

        problems.report(PlatformProblem.MESSAGES_LOST, "ogcloud.server.command", NOW, Duration.ofHours(1))
        problems.report(
            PlatformProblem.MESSAGES_LOST,
            "ogcloud.config.changed",
            NOW.plusSeconds(5),
            Duration.ofHours(24),
        )
        problems.report(PlatformProblem.HEARTBEATS_STALLED, "", NOW, Duration.ofMinutes(1))

        problems.standing() shouldContainExactly
            listOf(
                StandingProblem(PlatformProblem.HEARTBEATS_STALLED, NOW, ""),
                StandingProblem(PlatformProblem.MESSAGES_LOST, NOW, "ogcloud.config.changed"),
            )
        val left = Duration.ofMillis(valkey.sync().pttl(ValkeyKeys.problem(PlatformProblem.MESSAGES_LOST.name)))
        (left > Duration.ofHours(23) && left <= Duration.ofHours(24)) shouldBe true

        problems.clear(PlatformProblem.HEARTBEATS_STALLED)
        problems.standing().map { it.problem } shouldContainExactly listOf(PlatformProblem.MESSAGES_LOST)
    }

    @Test
    fun `cooldowns, crash failures and read models`() {
        val cooldowns = ValkeyScalingCooldownStore(valkey)
        val failures = ValkeyCrashFailureStore(valkey)
        val readModels = ValkeyReadModelStore(valkey)
        val lobby = GroupId("lobby")

        cooldowns.record(lobby, NOW, Duration.ofMinutes(1))
        cooldowns.lastScaledAt(lobby) shouldBe NOW

        fun fail(
            server: Long,
            at: Instant,
            reason: String,
        ) = failures.record(lobby, UUID(4, server), StartFailure(at, reason), Duration.ofMinutes(10))

        failures.last(lobby) shouldBe null
        fail(1, NOW.minus(Duration.ofMinutes(20)), "pod failed")
        fail(2, NOW, "server exited with 1")
        fail(3, NOW, "server exited with 137 (OOMKilled)")
        // Two pods failing in the same millisecond are two failures.
        failures.failures(lobby) shouldContainExactly listOf(NOW, NOW)
        failures.last(lobby) shouldBe StartFailure(NOW, "server exited with 137 (OOMKilled)")

        failures.pause(lobby)
        valkey.sync().pttl(ValkeyKeys.crashLoopPaused(lobby)) shouldBe -1L
        failures.forget(lobby)
        failures.failures(lobby) shouldBe emptyList()
        failures.isPaused(lobby) shouldBe true
        // Why the group is paused is what an admin looks for, also when one of its servers made it after all.
        failures.last(lobby)?.reason shouldBe "server exited with 137 (OOMKilled)"
        fail(4, NOW, "pod failed")
        failures.clear(lobby)
        failures.isPaused(lobby) shouldBe false
        failures.failures(lobby) shouldBe emptyList()
        failures.last(lobby) shouldBe null
        fail(5, NOW, "pod failed")
        failures.forget(lobby)
        failures.last(lobby) shouldBe null

        readModels.put(ReadModelKind.GROUP, "lobby", byteArrayOf(1, 2, 3))
        readModels.get(ReadModelKind.GROUP, "lobby")?.toList() shouldBe listOf<Byte>(1, 2, 3)
        readModels.put(ReadModelKind.GROUP, "bedwars", byteArrayOf(4))
        readModels.put(ReadModelKind.PERMISSION_GROUP, "vip", byteArrayOf(5))
        readModels.ids(ReadModelKind.GROUP) shouldBe setOf("lobby", "bedwars")
        readModels.delete(ReadModelKind.GROUP, "lobby")
        readModels.get(ReadModelKind.GROUP, "lobby") shouldBe null
    }

    @Test
    fun `held messages count once each, by rule and player, within the time`() {
        val counter = ValkeyHeldMessageCounter(valkey)
        val (rule, player) = UUID(5, 1) to UUID(5, 2)
        val window = Duration.ofMinutes(10)

        fun count(
            message: Long,
            at: Instant = NOW,
        ) = counter.count(rule, player, UUID(6, message), at, window)

        count(1, NOW.minus(window).minusMillis(1)) shouldBe 1
        count(2) shouldBe 1
        count(3) shouldBe 2
        count(3) shouldBe 2
        counter.count(rule, UUID(5, 3), UUID(6, 4), NOW, window) shouldBe 1
        valkey.sync().pttl(ValkeyKeys.chatRuleHits(rule, player)) shouldBeInRange 1L..window.toMillis()

        counter.forget(rule, player)
        count(5) shouldBe 1
    }

    @Test
    fun `player profiles expire, the other read models stay`() {
        val readModels = ValkeyReadModelStore(valkey)
        val ttl = { kind: ReadModelKind -> valkey.sync().ttl(ValkeyKeys.readModel(kind, "x")) }
        val fresh = ValkeyKeys.PLAYER_PROFILE_TTL.seconds.let { it - 30..it }

        listOf(ReadModelKind.PLAYER_PROFILE, ReadModelKind.GROUP).forEach { readModels.put(it, "x", byteArrayOf(1)) }
        ttl(ReadModelKind.PLAYER_PROFILE) shouldBeInRange fresh
        ttl(ReadModelKind.GROUP) shouldBe -1

        valkey.sync().expire(ValkeyKeys.readModel(ReadModelKind.PLAYER_PROFILE, "x"), 60)
        listOf(ReadModelKind.PLAYER_PROFILE, ReadModelKind.GROUP).forEach {
            readModels.replace(it, "x", byteArrayOf(1), byteArrayOf(1)) shouldBe true
        }
        ttl(ReadModelKind.PLAYER_PROFILE) shouldBeInRange fresh
        ttl(ReadModelKind.GROUP) shouldBe -1
    }

    @Test
    fun `a read model is replaced only while it is still the expected copy`() {
        val readModels = ValkeyReadModelStore(valkey)

        readModels.replace(
            ReadModelKind.NPCS_BY_GROUP,
            "lobby",
            expected = byteArrayOf(1),
            encoded = byteArrayOf(2),
        ) shouldBe
            false
        readModels.replace(ReadModelKind.NPCS_BY_GROUP, "lobby", expected = null, encoded = byteArrayOf(2)) shouldBe
            true
        readModels.replace(ReadModelKind.NPCS_BY_GROUP, "lobby", expected = null, encoded = byteArrayOf(3)) shouldBe
            false
        readModels.replace(
            ReadModelKind.NPCS_BY_GROUP,
            "lobby",
            expected = byteArrayOf(9),
            encoded = byteArrayOf(3),
        ) shouldBe
            false
        readModels.replace(
            ReadModelKind.NPCS_BY_GROUP,
            "lobby",
            expected = byteArrayOf(2),
            encoded = byteArrayOf(3),
        ) shouldBe
            true
        readModels.get(ReadModelKind.NPCS_BY_GROUP, "lobby")?.toList() shouldBe listOf<Byte>(3)
        readModels.replace(ReadModelKind.NPCS_BY_GROUP, "lobby", expected = byteArrayOf(3), encoded = null) shouldBe
            true
        readModels.get(ReadModelKind.NPCS_BY_GROUP, "lobby") shouldBe null
    }

    @Test
    fun `rotated refresh tokens are remembered until their own expiry`() {
        val rotated = ValkeyRotatedTokenStore(valkey)

        rotated.remember("ab12", RotatedToken("authorization-1", NOW), Duration.ofMinutes(5))

        rotated.find("ab12") shouldBe RotatedToken("authorization-1", NOW)
        rotated.find("cd34") shouldBe null
        valkey.sync().pttl(ValkeyKeys.rotatedRefreshToken("ab12")) shouldBeInRange 1L..Duration.ofMinutes(5).toMillis()
        // Releases before D-0312 stored no time; those tokens were rotated long ago.
        valkey.sync().set(ValkeyKeys.rotatedRefreshToken("ef56"), "authorization-2".utf8())
        rotated.find("ef56") shouldBe RotatedToken("authorization-2", Instant.EPOCH)
    }

    @Test
    fun `a token bucket allows its burst, then refills at its rate`() {
        val limiter = ValkeyRateLimiter(valkey)
        val limit = RateLimit(capacity = 2, perMinute = 60)
        val client = "203.0.113.7"

        limiter.tryAcquire("login", client, limit, NOW).allowed shouldBe true
        limiter.tryAcquire("login", client, limit, NOW).allowed shouldBe true
        limiter.tryAcquire("login", client, limit, NOW) shouldBe RateDecision(false, Duration.ofSeconds(1))

        limiter.tryAcquire("login", client, limit, NOW.plusMillis(1000)).allowed shouldBe true
        limiter.tryAcquire("login", "198.51.100.1", limit, NOW).allowed shouldBe true
        limiter.tryAcquire("api", client, limit, NOW).allowed shouldBe true
        val key = ValkeyKeys.rateLimit("login", client)
        valkey.sync().pttl(key) shouldBeInRange 1L..Duration.ofSeconds(2).toMillis()
    }

    @Test
    fun `a refilled bucket allows its burst again`() {
        val limiter = ValkeyRateLimiter(valkey)
        val limit = RateLimit(capacity = 1, perMinute = 1)
        listOf("mira", "noah").forEach { limiter.tryAcquire("account", it, limit, NOW).allowed shouldBe true }

        limiter.refill("account", "mira")

        limiter.tryAcquire("account", "mira", limit, NOW).allowed shouldBe true
        limiter.tryAcquire("account", "noah", limit, NOW).allowed shouldBe false
    }

    @Test
    fun `callers whose clocks differ do not refill a bucket`() {
        val limiter = ValkeyRateLimiter(valkey)
        val limit = RateLimit(capacity = 2, perMinute = 60)
        val behind = NOW.minusSeconds(1)

        val allowed =
            List(5) { listOf(NOW, behind) }.flatten().count { limiter.tryAcquire("api", "noah", limit, it).allowed }

        allowed shouldBe limit.capacity
    }

    @Test
    fun `a one-time value is taken once and expires with its ttl`() {
        val store = ValkeyOneTimeStore(valkey)

        store.put(OneTimeKind.SSE_TICKET, "hash-1", "user:1", Duration.ofSeconds(30))

        valkey.sync().pttl(ValkeyKeys.oneTime(OneTimeKind.SSE_TICKET, "hash-1")) shouldBeInRange
            1L..Duration.ofSeconds(30).toMillis()
        repeat(2) { store.read(OneTimeKind.SSE_TICKET, "hash-1") shouldBe "user:1" }
        store.take(OneTimeKind.SSE_TICKET, "hash-1") shouldBe "user:1"
        store.take(OneTimeKind.SSE_TICKET, "hash-1") shouldBe null
    }
}
