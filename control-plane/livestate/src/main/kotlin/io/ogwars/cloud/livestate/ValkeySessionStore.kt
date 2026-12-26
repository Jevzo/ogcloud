package io.ogwars.cloud.livestate

import io.ogwars.cloud.domain.session.OnlineFilter
import io.ogwars.cloud.domain.session.PlayerSession
import io.ogwars.cloud.domain.store.Revisioned
import io.ogwars.cloud.domain.store.SessionStore
import io.lettuce.core.SetArgs
import org.slf4j.LoggerFactory
import java.time.Instant
import java.util.UUID

class ValkeySessionStore(
    private val valkey: ValkeyConnection,
) : SessionStore {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun put(session: PlayerSession): PlayerSession? =
        write(session, onlyCreate = false)?.let { decoded(session.playerUuid, it) }

    override fun createIfAbsent(session: PlayerSession): Boolean = write(session, onlyCreate = true) == null

    /** The data that was there. */
    private fun write(
        session: PlayerSession,
        onlyCreate: Boolean,
    ): ByteArray? =
        valkey.evalData(
            LuaScripts.PUT_SESSION,
            listOf(
                ValkeyKeys.session(session.playerUuid),
                ValkeyKeys.sessionName(session.playerName),
                ValkeyKeys.ONLINE_PLAYERS,
            ),
            RecordCodec.encode(session),
            ValkeyKeys.SESSION_TTL.millisArg(),
            session.playerUuid.toString().utf8(),
            (if (onlyCreate) "1" else "0").utf8(),
        )

    /** A session nobody can read counts as none and goes, so the next login or snapshot writes a good one. */
    override fun get(playerUuid: UUID): Revisioned<PlayerSession>? {
        val (revision, data) = valkey.readRecords(listOf(ValkeyKeys.session(playerUuid))).single() ?: return null
        val session = decoded(playerUuid, data)
        if (session == null) remove(playerUuid, revision)
        return session?.let { Revisioned(it, revision) }
    }

    override fun findAll(playerUuids: Collection<UUID>): Map<UUID, PlayerSession> =
        readable(playerUuids).associateBy { it.playerUuid }

    override fun findByName(name: String): Revisioned<PlayerSession>? =
        valkey
            .sync()
            .get(ValkeyKeys.sessionName(name))
            ?.let { get(it.utf8().storedUuid()) }

    override fun compareAndSet(
        expectedRevision: Long,
        updated: PlayerSession,
    ): Boolean =
        valkey.evalLong(
            LuaScripts.COMPARE_AND_SET,
            listOf(ValkeyKeys.session(updated.playerUuid), ValkeyKeys.sessionName(updated.playerName)),
            expectedRevision.toString().utf8(),
            RecordCodec.encode(updated),
            ValkeyKeys.SESSION_TTL.millisArg(),
        ) == 1L

    override fun remove(session: Revisioned<PlayerSession>): Boolean =
        remove(session.value.playerUuid, session.revision, session.value.playerName)

    private fun remove(
        playerUuid: UUID,
        revision: Long,
        name: String? = null,
    ): Boolean =
        valkey.evalLong(
            LuaScripts.REMOVE_SESSION,
            listOfNotNull(
                ValkeyKeys.session(playerUuid),
                ValkeyKeys.ONLINE_PLAYERS,
                name?.let(ValkeyKeys::sessionName),
            ),
            revision.toString().utf8(),
            playerUuid.toString().utf8(),
        ) == 1L

    override fun markLeft(
        playerUuid: UUID,
        at: Instant,
    ) {
        val expiry = SetArgs().px(ValkeyKeys.PLAYER_LEFT_TTL.toMillis())
        valkey.sync().set(ValkeyKeys.playerLeft(playerUuid), at.toEpochMilli().toString().utf8(), expiry)
    }

    override fun leftAt(playerUuid: UUID): Instant? =
        valkey.sync().get(ValkeyKeys.playerLeft(playerUuid))?.let { Instant.ofEpochMilli(it.utf8().toLong()) }

    /** Players whose session expired without a disconnect (e.g. a crashed proxy) are pruned on the way. */
    override fun onlinePlayers(): Set<UUID> {
        val players = valkey.sync().smembers(ValkeyKeys.ONLINE_PLAYERS).map { it.utf8().storedUuid() }
        val sessions = valkey.readRecords(players.map(ValkeyKeys::session))
        val (live, expired) = players.zip(sessions).partition { it.second != null }
        valkey.prune(ValkeyKeys.ONLINE_PLAYERS, expired.map { it.first }, ValkeyKeys::session)
        return live.map { it.first }.toSet()
    }

    override fun listOnline(
        after: UUID?,
        limit: Int,
        filter: OnlineFilter,
    ): List<PlayerSession> {
        val candidates =
            valkey
                .sync()
                .smembers(ValkeyKeys.ONLINE_PLAYERS)
                .map { it.utf8().storedUuid() }
                .filter { after == null || it > after }
                .sorted()
        val sessions = mutableListOf<PlayerSession>()
        // In chunks of their own size, since a filter may read every session for a short page.
        for (chunk in candidates.chunked(READ_AT_ONCE)) {
            sessions += readable(chunk).filter(filter::keeps).take(limit - sessions.size)
            if (sessions.size == limit) break
        }
        return sessions
    }

    private fun readable(playerUuids: Collection<UUID>): List<PlayerSession> {
        if (playerUuids.isEmpty()) return emptyList()
        val records = valkey.readRecords(playerUuids.map(ValkeyKeys::session))
        return playerUuids.zip(records).mapNotNull { (player, record) -> record?.let { decoded(player, it.second) } }
    }

    private fun decoded(
        playerUuid: UUID,
        data: ByteArray,
    ): PlayerSession? {
        val key = ValkeyKeys.session(playerUuid)
        return log.skipUnreadable(key) { RecordCodec.decodeSession(key, data) }
    }

    private companion object {
        const val READ_AT_ONCE = 500
    }
}
