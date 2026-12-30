package io.ogwars.cloud.livestate

import io.ogwars.cloud.domain.common.IdGenerator
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.problem.PlatformProblem
import io.ogwars.cloud.domain.problem.StandingProblem
import io.ogwars.cloud.domain.store.CrashFailureStore
import io.ogwars.cloud.domain.store.HeldMessageCounter
import io.ogwars.cloud.domain.store.LockManager
import io.ogwars.cloud.domain.store.OneTimeKind
import io.ogwars.cloud.domain.store.OneTimeStore
import io.ogwars.cloud.domain.store.ProblemStore
import io.ogwars.cloud.domain.store.RateDecision
import io.ogwars.cloud.domain.store.RateLimit
import io.ogwars.cloud.domain.store.RateLimiter
import io.ogwars.cloud.domain.store.ReadModelKind
import io.ogwars.cloud.domain.store.ReadModelStore
import io.ogwars.cloud.domain.store.RotatedToken
import io.ogwars.cloud.domain.store.RotatedTokenStore
import io.ogwars.cloud.domain.store.ScalingCooldownStore
import io.ogwars.cloud.domain.store.StartFailure
import io.ogwars.cloud.domain.store.UnsavedWorldStore
import io.lettuce.core.ScanArgs
import io.lettuce.core.ScanCursor
import io.lettuce.core.SetArgs
import java.time.Duration
import java.time.Instant
import java.util.UUID

class ValkeyLockManager(
    private val valkey: ValkeyConnection,
    private val tokens: IdGenerator,
) : LockManager {
    override fun tryAcquire(
        name: String,
        lease: Duration,
    ): AutoCloseable? {
        val token = tokens.next().toString()
        val acquired = valkey.sync().set(ValkeyKeys.lock(name), token.utf8(), SetArgs().nx().px(lease.toMillis()))
        if (acquired != OK) return null
        return AutoCloseable {
            valkey.evalLong(LuaScripts.RELEASE_LOCK, listOf(ValkeyKeys.lock(name)), token.utf8())
        }
    }

    private companion object {
        const val OK = "OK"
    }
}

class ValkeyScalingCooldownStore(
    private val valkey: ValkeyConnection,
) : ScalingCooldownStore {
    override fun lastScaledAt(groupId: GroupId): Instant? =
        valkey.sync().get(ValkeyKeys.scalingCooldown(groupId))?.let { Instant.ofEpochMilli(it.utf8().toLong()) }

    override fun record(
        groupId: GroupId,
        at: Instant,
        cooldown: Duration,
    ) {
        // A zero cooldown still needs a positive expiry; the value is irrelevant once it passes.
        val ttl = maxOf(cooldown, Duration.ofMillis(1))
        valkey.sync().set(
            ValkeyKeys.scalingCooldown(groupId),
            at.toEpochMilli().toString().utf8(),
            SetArgs().px(ttl.toMillis()),
        )
    }
}

class ValkeyCrashFailureStore(
    private val valkey: ValkeyConnection,
) : CrashFailureStore {
    override fun record(
        groupId: GroupId,
        serverId: UUID,
        failure: StartFailure,
        window: Duration,
    ) {
        val millis = failure.at.toEpochMilli()
        valkey.sync().hset(
            ValkeyKeys.crashLoopLast(groupId),
            mapOf(AT to millis.toString().utf8(), REASON to failure.reason.utf8()),
        )
        // The server id keeps simultaneous failures of different pods apart.
        valkey.evalLong(
            LuaScripts.RECORD_IN_WINDOW,
            listOf(ValkeyKeys.crashLoop(groupId)),
            millis.toString().utf8(),
            "$millis:$serverId".utf8(),
            window.millisArg(),
        )
    }

    override fun failures(groupId: GroupId): List<Instant> =
        valkey
            .sync()
            .zrangeWithScores(ValkeyKeys.crashLoop(groupId), 0, -1)
            .map { Instant.ofEpochMilli(it.score.toLong()) }

    override fun last(groupId: GroupId): StartFailure? {
        val (at, reason) =
            valkey.sync().hmget(ValkeyKeys.crashLoopLast(groupId), AT, REASON).map { it.getValueOrElse(null)?.utf8() }
        return at?.let { StartFailure(Instant.ofEpochMilli(it.toLong()), reason.orEmpty()) }
    }

    override fun forget(groupId: GroupId) {
        valkey.sync().del(ValkeyKeys.crashLoop(groupId))
        if (!isPaused(groupId)) valkey.sync().del(ValkeyKeys.crashLoopLast(groupId))
    }

    override fun pause(groupId: GroupId) {
        valkey.sync().set(ValkeyKeys.crashLoopPaused(groupId), PAUSED)
    }

    override fun isPaused(groupId: GroupId): Boolean = valkey.sync().exists(ValkeyKeys.crashLoopPaused(groupId)) == 1L

    override fun clear(groupId: GroupId) {
        valkey.sync().del(
            ValkeyKeys.crashLoop(groupId),
            ValkeyKeys.crashLoopPaused(groupId),
            ValkeyKeys.crashLoopLast(groupId),
        )
    }

    private companion object {
        const val AT = "at"
        const val REASON = "reason"
        val PAUSED = "1".utf8()
    }
}

class ValkeyHeldMessageCounter(
    private val valkey: ValkeyConnection,
) : HeldMessageCounter {
    override fun count(
        ruleId: UUID,
        playerUuid: UUID,
        messageId: UUID,
        at: Instant,
        window: Duration,
    ): Int =
        valkey
            .evalLong(
                LuaScripts.RECORD_IN_WINDOW,
                listOf(ValkeyKeys.chatRuleHits(ruleId, playerUuid)),
                at.toEpochMilli().toString().utf8(),
                messageId.toString().utf8(),
                window.millisArg(),
            ).toInt()

    override fun forget(
        ruleId: UUID,
        playerUuid: UUID,
    ) {
        valkey.sync().del(ValkeyKeys.chatRuleHits(ruleId, playerUuid))
    }
}

class ValkeyUnsavedWorldStore(
    private val valkey: ValkeyConnection,
) : UnsavedWorldStore {
    override fun mark(
        groupId: GroupId,
        serverId: UUID,
    ): Boolean {
        val server = serverId.toString()
        return valkey.sync().setGet(ValkeyKeys.unsavedWorld(groupId), server.utf8())?.utf8() != server
    }

    override fun isMarked(groupId: GroupId): Boolean = valkey.sync().exists(ValkeyKeys.unsavedWorld(groupId)) == 1L

    override fun clear(groupId: GroupId) {
        valkey.sync().del(ValkeyKeys.unsavedWorld(groupId))
    }
}

class ValkeyProblemStore(
    private val valkey: ValkeyConnection,
) : ProblemStore {
    override fun report(
        problem: PlatformProblem,
        detail: String,
        at: Instant,
        keep: Duration,
    ) {
        valkey.evalLong(
            LuaScripts.REPORT_PROBLEM,
            listOf(ValkeyKeys.problem(problem.name)),
            at.toEpochMilli().toString().utf8(),
            detail.utf8(),
            keep.millisArg(),
        )
    }

    override fun clear(problem: PlatformProblem) {
        valkey.sync().del(ValkeyKeys.problem(problem.name))
    }

    override fun standing(): List<StandingProblem> =
        PlatformProblem.entries.mapNotNull { problem ->
            val (since, detail) =
                valkey.sync().hmget(ValkeyKeys.problem(problem.name), SINCE, DETAIL).map { it.getValueOrElse(null) }
            since?.let { StandingProblem(problem, Instant.ofEpochMilli(it.utf8().toLong()), detail?.utf8().orEmpty()) }
        }

    private companion object {
        const val SINCE = "since"
        const val DETAIL = "detail"
    }
}

class ValkeyReadModelStore(
    private val valkey: ValkeyConnection,
) : ReadModelStore {
    override fun put(
        kind: ReadModelKind,
        id: String,
        encoded: ByteArray,
    ) {
        valkey.sync().set(ValkeyKeys.readModel(kind, id), encoded, ttlOf(kind)?.let { SetArgs().px(it) } ?: SetArgs())
    }

    override fun get(
        kind: ReadModelKind,
        id: String,
    ): ByteArray? = valkey.sync().get(ValkeyKeys.readModel(kind, id))

    override fun delete(
        kind: ReadModelKind,
        id: String,
    ) {
        valkey.sync().del(ValkeyKeys.readModel(kind, id))
    }

    override fun replace(
        kind: ReadModelKind,
        id: String,
        expected: ByteArray?,
        encoded: ByteArray?,
    ): Boolean =
        valkey.evalLong(
            LuaScripts.REPLACE_READ_MODEL,
            listOf(ValkeyKeys.readModel(kind, id)),
            flag(expected != null),
            expected ?: EMPTY,
            flag(encoded != null),
            encoded ?: EMPTY,
            (ttlOf(kind) ?: Duration.ZERO).millisArg(),
        ) == 1L

    private fun ttlOf(kind: ReadModelKind) =
        ValkeyKeys.PLAYER_PROFILE_TTL.takeIf { kind == ReadModelKind.PLAYER_PROFILE }

    private fun flag(set: Boolean) = (if (set) "1" else "0").utf8()

    // SCAN walks the keyspace in small steps instead of blocking Valkey like KEYS.
    override fun ids(kind: ReadModelKind): Set<String> {
        val prefix = ValkeyKeys.readModel(kind, "")
        val ids = mutableSetOf<String>()
        var cursor = ScanCursor.INITIAL
        do {
            val page = valkey.sync().scan(cursor, ScanArgs.Builder.matches("$prefix*").limit(SCAN_PAGE))
            page.keys.mapTo(ids) { it.removePrefix(prefix) }
            cursor = page
        } while (!page.isFinished)
        return ids
    }

    private companion object {
        const val SCAN_PAGE = 500L
        val EMPTY = ByteArray(0)
    }
}

class ValkeyRotatedTokenStore(
    private val valkey: ValkeyConnection,
) : RotatedTokenStore {
    override fun remember(
        tokenHash: String,
        token: RotatedToken,
        ttl: Duration,
    ) {
        valkey.sync().set(
            ValkeyKeys.rotatedRefreshToken(tokenHash),
            "${token.authorizationId}$SEPARATOR${token.rotatedAt.toEpochMilli()}".utf8(),
            SetArgs().px(ttl.toMillis()),
        )
    }

    override fun find(tokenHash: String): RotatedToken? {
        val stored = valkey.sync().get(ValkeyKeys.rotatedRefreshToken(tokenHash))?.utf8() ?: return null
        // Entries from before D-0312 hold the id alone, for up to 30 days.
        val rotatedAt = stored.substringAfter(SEPARATOR, "0").toLong()
        return RotatedToken(stored.substringBefore(SEPARATOR), Instant.ofEpochMilli(rotatedAt))
    }

    private companion object {
        const val SEPARATOR = "@"
    }
}

class ValkeyRateLimiter(
    private val valkey: ValkeyConnection,
) : RateLimiter {
    override fun tryAcquire(
        bucket: String,
        client: String,
        limit: RateLimit,
        at: Instant,
    ): RateDecision {
        val waitMillis =
            valkey.evalLong(
                LuaScripts.TOKEN_BUCKET,
                listOf(ValkeyKeys.rateLimit(bucket, client)),
                limit.capacity.toString().utf8(),
                limit.perMinute.toString().utf8(),
                at.toEpochMilli().toString().utf8(),
            )
        return RateDecision(waitMillis == 0L, Duration.ofMillis(waitMillis))
    }

    override fun refill(
        bucket: String,
        client: String,
    ) {
        // A bucket without a key is full.
        valkey.sync().del(ValkeyKeys.rateLimit(bucket, client))
    }
}

class ValkeyOneTimeStore(
    private val valkey: ValkeyConnection,
) : OneTimeStore {
    override fun put(
        kind: OneTimeKind,
        id: String,
        value: String,
        ttl: Duration,
    ) {
        valkey.sync().set(ValkeyKeys.oneTime(kind, id), value.utf8(), SetArgs().px(ttl.toMillis()))
    }

    override fun take(
        kind: OneTimeKind,
        id: String,
    ): String? = valkey.sync().getdel(ValkeyKeys.oneTime(kind, id))?.utf8()

    override fun read(
        kind: OneTimeKind,
        id: String,
    ): String? = valkey.sync().get(ValkeyKeys.oneTime(kind, id))?.utf8()
}
