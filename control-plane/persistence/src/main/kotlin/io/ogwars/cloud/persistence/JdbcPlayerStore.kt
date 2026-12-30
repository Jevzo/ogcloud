package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.permission.PlayerRank
import io.ogwars.cloud.domain.player.Player
import io.ogwars.cloud.domain.privacy.FormerName
import io.ogwars.cloud.domain.store.PlayerStore
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.Instant
import java.util.UUID

@Repository
class JdbcPlayerStore(
    private val jdbc: JdbcClient,
) : PlayerStore {
    override fun find(uuid: UUID): Player? =
        jdbc
            .sql("select * from players where uuid = :uuid")
            .param("uuid", uuid)
            .query(PLAYER)
            .optional()
            .orElse(null)

    override fun names(uuids: Collection<UUID>): Map<UUID, String> =
        if (uuids.isEmpty()) {
            emptyMap()
        } else {
            jdbc
                .sql("select uuid, name from players where uuid in (:uuids)")
                .param("uuids", uuids)
                .query { rs, _ -> rs.uuid("uuid") to rs.getString("name") }
                .list()
                .toMap()
        }

    override fun delete(uuid: UUID): Boolean =
        jdbc.sql("delete from players where uuid = :uuid").param("uuid", uuid).update() > 0

    // Names change; the most recently seen holder of a name wins.
    override fun findByName(name: String): Player? =
        jdbc
            .sql("select * from players where lower(name) = lower(:name) order by last_seen_at desc limit 1")
            .param("name", name)
            .query(PLAYER)
            .optional()
            .orElse(null)

    override fun list(
        namePrefix: String?,
        after: UUID?,
        limit: Int,
        rank: String?,
    ): List<Player> =
        jdbc
            .sql(
                """
                select * from players
                where lower(name) like :pattern escape '\' and uuid > :after
                  and (:rank::text is null or permission_group_id = :rank)
                order by uuid limit :limit
                """.trimIndent(),
            ).param("pattern", namePrefix?.lowercase()?.let { likePrefix(it) } ?: "%")
            .param("after", after ?: MIN_ID)
            .param("rank", rank)
            .param("limit", limit)
            .query(PLAYER)
            .list()

    override fun search(
        namePrefix: String,
        limit: Int,
    ): List<Player> =
        jdbc
            .sql(
                """
                select * from players where lower(name) like :pattern escape '\'
                order by lower(name) = :name desc, last_seen_at desc, uuid limit :limit
                """.trimIndent(),
            ).param("pattern", likePrefix(namePrefix.lowercase()))
            .param("name", namePrefix.lowercase())
            .param("limit", limit)
            .query(PLAYER)
            .list()

    override fun formerNames(uuid: UUID): List<FormerName> =
        jdbc
            .sql("select name, used_until from player_former_names where player_uuid = ? order by used_until desc")
            .param(uuid)
            .query { rs, _ -> FormerName(rs.getString("name"), rs.instant("used_until")) }
            .list()

    // Logins wait for this write, so its commit does not wait for the disk; a crash loses at most the latest seen
    // times and names, which the next login writes again (D-0181).
    override fun recordSeen(
        uuid: UUID,
        name: String,
        at: Instant,
        defaultRank: PlayerRank,
    ): Player =
        jdbc
            .sql(
                """
                with $ASYNC_COMMIT,
                seen as (
                    insert into players (uuid, name, permission_group_id, rank_expires_at, first_seen_at, last_seen_at)
                    select :uuid, :name, :group, :expiresAt, :at, :at from async_commit
                    on conflict (uuid) do update set name = excluded.name, last_seen_at = excluded.last_seen_at
                    returning old.name as former_name, new.*
                ),
                renamed as (
                    insert into player_former_names (player_uuid, name, used_until)
                    select uuid, former_name, :at from seen where lower(former_name) <> lower(name)
                    on conflict do nothing
                )
                select * from seen
                """.trimIndent(),
            ).param("uuid", uuid)
            .param("name", name)
            .param("group", defaultRank.groupId)
            .param("expiresAt", defaultRank.expiresAt?.toTimestamp())
            .param("at", at.toTimestamp())
            .query(PLAYER)
            .single()

    override fun recordLeft(
        uuid: UUID,
        at: Instant,
    ) {
        jdbc
            .sql("update players set last_seen_at = :at where uuid = :uuid and last_seen_at < :at")
            .param("uuid", uuid)
            .param("at", at.toTimestamp())
            .update()
    }

    override fun setReportNotices(
        uuid: UUID,
        shown: Boolean,
    ) {
        jdbc
            .sql(
                """
                update players set report_notices_off = :off, rank_version = rank_version + 1
                where uuid = :uuid and report_notices_off <> :off
                """.trimIndent(),
            ).param("uuid", uuid)
            .param("off", !shown)
            .update()
    }

    override fun setHidden(
        uuid: UUID,
        hidden: Boolean,
        at: Instant,
    ): Long =
        jdbc
            .sql(
                """
                update players set hidden_since = case when :hidden then coalesce(hidden_since, :at) end,
                    rank_version = rank_version + ((hidden_since is null) = :hidden)::int
                where uuid = :uuid
                returning rank_version
                """.trimIndent(),
            ).param("uuid", uuid)
            .param("hidden", hidden)
            .param("at", at.toTimestamp())
            .query(Long::class.java)
            .optional()
            .orElseThrow { NoSuchElementException("Player $uuid does not exist") }

    override fun updateRank(rank: PlayerRank): Long =
        jdbc
            .sql(
                """
                update players set permission_group_id = :group, rank_expires_at = :expiresAt,
                    rank_version = rank_version + 1
                where uuid = :uuid
                returning rank_version
                """.trimIndent(),
            ).param("uuid", rank.playerUuid)
            .param("group", rank.groupId)
            .param("expiresAt", rank.expiresAt?.toTimestamp())
            .query(Long::class.java)
            .optional()
            .orElseThrow { NoSuchElementException("Player ${rank.playerUuid} does not exist") }

    override fun resetExpiredRank(
        playerUuid: UUID,
        defaultGroupId: String,
        now: Instant,
    ): Long? =
        jdbc
            .sql(
                """
                update players set permission_group_id = :group, rank_expires_at = null, rank_version = rank_version + 1
                where uuid = :uuid and rank_expires_at <= :now
                returning rank_version
                """.trimIndent(),
            ).param("uuid", playerUuid)
            .param("group", defaultGroupId)
            .param("now", now.toTimestamp())
            .query(Long::class.java)
            .optional()
            .orElse(null)

    override fun withExpiredRanks(
        now: Instant,
        limit: Int,
    ): List<Player> =
        jdbc
            .sql("select * from players where rank_expires_at <= :now order by rank_expires_at limit :limit")
            .param("now", now.toTimestamp())
            .param("limit", limit)
            .query(PLAYER)
            .list()

    private companion object {
        val PLAYER =
            RowMapper { rs, _ ->
                val uuid = rs.uuid("uuid")
                Player(
                    uuid = uuid,
                    name = rs.getString("name"),
                    rank = PlayerRank(uuid, rs.getString("permission_group_id"), rs.instantOrNull("rank_expires_at")),
                    rankVersion = rs.getLong("rank_version"),
                    firstSeenAt = rs.instant("first_seen_at"),
                    lastSeenAt = rs.instant("last_seen_at"),
                    reportNotices = !rs.getBoolean("report_notices_off"),
                    hiddenSince = rs.instantOrNull("hidden_since"),
                )
            }
    }
}
