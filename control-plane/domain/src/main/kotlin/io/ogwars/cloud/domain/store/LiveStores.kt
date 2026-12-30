package io.ogwars.cloud.domain.store

import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.moderation.ChatLine
import io.ogwars.cloud.domain.overview.LoadSample
import io.ogwars.cloud.domain.problem.PlatformProblem
import io.ogwars.cloud.domain.problem.StandingProblem
import io.ogwars.cloud.domain.server.Server
import io.ogwars.cloud.domain.session.OnlineFilter
import io.ogwars.cloud.domain.session.PlayerSession
import java.time.Duration
import java.time.Instant
import java.util.UUID

// Ports for live state in Valkey (D-0062); the livestate module implements them.

/** A value with the revision a compare-and-set must present to replace it. */
data class Revisioned<T>(
    val value: T,
    val revision: Long,
)

interface ServerStateStore {
    /** Stores a new server; false if one with this id already exists. */
    fun create(server: Server): Boolean

    /** As [create], atomically refused while any other server of the group exists (STATIC groups share one volume). */
    fun createAlone(server: Server): Boolean

    fun get(id: UUID): Revisioned<Server>?

    fun listAll(): List<Revisioned<Server>>

    fun listByGroup(groupId: GroupId): List<Revisioned<Server>>

    /** Replaces the server only if it still has [expectedRevision]. */
    fun compareAndSet(
        expectedRevision: Long,
        updated: Server,
    ): Boolean

    /** Renews the records' time to live without changing them; one that is gone stays gone. */
    fun keepAlive(servers: Collection<Server>)

    fun delete(server: Server)
}

interface SessionStore {
    /** Creates or replaces the session at login, and returns the one it replaced. */
    fun put(session: PlayerSession): PlayerSession?

    /** Creates the session only if the player has none, e.g. when a snapshot restores it; false if one exists. */
    fun createIfAbsent(session: PlayerSession): Boolean

    fun get(playerUuid: UUID): Revisioned<PlayerSession>?

    /** The sessions of those among [playerUuids] who are online. */
    fun findAll(playerUuids: Collection<UUID>): Map<UUID, PlayerSession>

    fun findByName(name: String): Revisioned<PlayerSession>?

    fun compareAndSet(
        expectedRevision: Long,
        updated: PlayerSession,
    ): Boolean

    /** Removes the session only if it is still the one read; a reconnect in between keeps the new one. */
    fun remove(session: Revisioned<PlayerSession>): Boolean

    /** Remembers for a few minutes when the player left. */
    fun markLeft(
        playerUuid: UUID,
        at: Instant,
    )

    /** When the player last left, if that was in the last few minutes. */
    fun leftAt(playerUuid: UUID): Instant?

    fun onlinePlayers(): Set<UUID>

    /** Online players ordered by uuid, starting after [after], that [filter] keeps; expired sessions are skipped. */
    fun listOnline(
        after: UUID?,
        limit: Int,
        filter: OnlineFilter = OnlineFilter.ALL,
    ): List<PlayerSession>
}

/** The sessions of all online players, read in pages. */
fun SessionStore.allOnline(): Sequence<PlayerSession> =
    sequence {
        var after: UUID? = null
        do {
            val page = listOnline(after, ONLINE_PAGE)
            yieldAll(page)
            after = page.lastOrNull()?.playerUuid
        } while (page.size == ONLINE_PAGE)
    }

private const val ONLINE_PAGE = 500

/** Mutual exclusion across replicas, as for the cleanup of expired logins. */
interface LockManager {
    /**
     * Returns the lock, or null when someone else holds it. Closing it releases it, unless its lease ran out and
     * somebody else has it by now.
     */
    fun tryAcquire(
        name: String,
        lease: Duration,
    ): AutoCloseable?
}

interface ScalingCooldownStore {
    fun lastScaledAt(groupId: GroupId): Instant?

    fun record(
        groupId: GroupId,
        at: Instant,
        cooldown: Duration,
    )
}

/** How often chat rules held somebody's messages back (D-0366). */
interface HeldMessageCounter {
    /** Counts [messageId], once however often it is told, and returns how many there were in the [window] before [at]. */
    fun count(
        ruleId: UUID,
        playerUuid: UUID,
        messageId: UUID,
        at: Instant,
        window: Duration,
    ): Int

    fun forget(
        ruleId: UUID,
        playerUuid: UUID,
    )
}

/** A server that ended before it ran, and why (D-0377). */
data class StartFailure(
    val at: Instant,
    val reason: String,
)

interface CrashFailureStore {
    /** Records [serverId]'s failure and forgets failures older than [window]. */
    fun record(
        groupId: GroupId,
        serverId: UUID,
        failure: StartFailure,
        window: Duration,
    )

    fun failures(groupId: GroupId): List<Instant>

    /** The newest failure, until a server makes it or, once the group is paused, until an admin resumes it. */
    fun last(groupId: GroupId): StartFailure?

    /** Forgets the failures; a latched pause stays, and with it why the last server failed. */
    fun forget(groupId: GroupId)

    /** Latches the pause; it outlives the failure window. */
    fun pause(groupId: GroupId)

    fun isPaused(groupId: GroupId): Boolean

    /** Called when an admin resumes a paused group: clears the latch and the failures. */
    fun clear(groupId: GroupId)
}

/** STATIC groups whose volume holds files that no push saved, so another template does not replace them (D-0320). */
interface UnsavedWorldStore {
    /** Remembers that [serverId] ended without a save; false when that is known already. */
    fun mark(
        groupId: GroupId,
        serverId: UUID,
    ): Boolean

    fun isMarked(groupId: GroupId): Boolean

    /** A push saved the group's files, or its volume is gone. */
    fun clear(groupId: GroupId)
}

/** What is wrong with the platform right now (D-0336): whoever notices reports it, the API reads. */
interface ProblemStore {
    /** [problem] stands, since [at] if it is new; it is over once nobody reports it again for [keep]. */
    fun report(
        problem: PlatformProblem,
        detail: String,
        at: Instant,
        keep: Duration,
    )

    fun clear(problem: PlatformProblem)

    fun standing(): List<StandingProblem>
}

/** The dashboard's 24-hour load history (D-0213): the controller leader records, the API reads. */
interface LoadHistoryStore {
    /** Adds [sample] and forgets samples older than [kept] before it. */
    fun record(
        sample: LoadSample,
        kept: Duration,
    )

    /** Samples taken at or after [from], oldest first. */
    fun since(from: Instant): List<LoadSample>
}

/** What players wrote within the last 15 minutes, then forgotten but for what a report copied (D-0365). */
interface ChatMemory {
    /** [lines] written on one server; the same line twice counts once. */
    fun remember(
        serverId: UUID,
        lines: Collection<ChatLine>,
        now: Instant,
    )

    /**
     * What everybody could read on [current] and on the servers the player wrote on in the 15 minutes before [until], the
     * oldest first.
     */
    fun aroundPlayer(
        playerUuid: UUID,
        current: UUID?,
        until: Instant,
    ): List<ChatLine>

    /** What two players wrote to each other in private in the 15 minutes before [until], the oldest first. */
    fun between(
        first: String,
        second: String,
        until: Instant,
    ): List<ChatLine>

    /** Whom [playerName] wrote to or heard from in private lately, in small letters. */
    fun partners(
        playerName: String,
        now: Instant,
    ): List<String>
}

/**
 * Who was at the dashboard within the last 2 minutes, by their user id and by the account they play with, so the cases
 * they hold stay theirs (D-0363).
 */
interface UserPresence {
    fun seen(id: UUID)

    fun isAround(id: UUID): Boolean
}

/**
 * Encoded read models the gateway and load balancer serve from (D-0007); the controller writes them. Player profiles
 * expire a day after they were last written, everything else stays.
 */
interface ReadModelStore {
    fun put(
        kind: ReadModelKind,
        id: String,
        encoded: ByteArray,
    )

    fun get(
        kind: ReadModelKind,
        id: String,
    ): ByteArray?

    fun delete(
        kind: ReadModelKind,
        id: String,
    )

    /** Every stored id of [kind], so a resync can drop read models whose entity is gone (D-0100). */
    fun ids(kind: ReadModelKind): Set<String>

    /**
     * Writes [encoded], or deletes the read model when it is null, only while the stored copy is still [expected]
     * (null: absent). False if something else wrote it meanwhile.
     */
    fun replace(
        kind: ReadModelKind,
        id: String,
        expected: ByteArray?,
        encoded: ByteArray?,
    ): Boolean
}

/** A refresh token rotated away: the authorization it belonged to, and when it was swapped. */
data class RotatedToken(
    val authorizationId: String,
    val rotatedAt: Instant,
)

/** Refresh tokens rotated away, so presenting one again is detected as reuse (D-0090). */
interface RotatedTokenStore {
    fun remember(
        tokenHash: String,
        token: RotatedToken,
        ttl: Duration,
    )

    fun find(tokenHash: String): RotatedToken?
}

/** A token bucket: [capacity] requests at once, refilled at [perMinute] (D-0086). */
data class RateLimit(
    val capacity: Int,
    val perMinute: Int,
) {
    init {
        require(capacity > 0 && perMinute > 0) { "Rate limits must be positive" }
    }
}

/** Shared by every API replica; [retryAfter] is zero when the request may go ahead. */
data class RateDecision(
    val allowed: Boolean,
    val retryAfter: Duration,
)

interface RateLimiter {
    /** Takes a token from [client]'s bucket for one class of requests, e.g. sign-ins. */
    fun tryAcquire(
        bucket: String,
        client: String,
        limit: RateLimit,
        at: Instant,
    ): RateDecision

    /** Gives [client] the whole bucket back, as after a right password. */
    fun refill(
        bucket: String,
        client: String,
    )
}

/** Values that expire and can mostly be redeemed once; ids never hold the secrets themselves. */
interface OneTimeStore {
    fun put(
        kind: OneTimeKind,
        id: String,
        value: String,
        ttl: Duration,
    )

    /** Returns and deletes the value, atomically; null if it was taken or expired. */
    fun take(
        kind: OneTimeKind,
        id: String,
    ): String?

    /** Returns the value and leaves it, for what is asked for in pieces. */
    fun read(
        kind: OneTimeKind,
        id: String,
    ): String?
}
