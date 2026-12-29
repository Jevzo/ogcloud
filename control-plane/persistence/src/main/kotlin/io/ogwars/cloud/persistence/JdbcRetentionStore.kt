package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.retention.RetentionKind
import io.ogwars.cloud.domain.store.RetentionStore
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.Instant

@Repository
class JdbcRetentionStore(
    private val jdbc: JdbcClient,
) : RetentionStore {
    override fun countOlderThan(
        kind: RetentionKind,
        cutoff: Instant,
    ): Long {
        val (table, column) = target(kind)
        return jdbc
            .sql("select count(*) from $table where $column < :cutoff")
            .param("cutoff", cutoff.toTimestamp())
            .query(Long::class.java)
            .single()
    }

    // Deleting through a limited sub-select keeps each batch, and its locks, short.
    override fun deleteOlderThan(
        kind: RetentionKind,
        cutoff: Instant,
        limit: Int,
    ): Int {
        val (table, column) = target(kind)
        return jdbc
            .sql("delete from $table where ctid in (select ctid from $table where $column < :cutoff limit :limit)")
            .param("cutoff", cutoff.toTimestamp())
            .param("limit", limit)
            .update()
    }

    /** The table that holds [kind], and the column its age counts from. */
    private fun target(kind: RetentionKind): Pair<String, String> =
        when (kind) {
            RetentionKind.AUDIT_LOG -> "audit_log" to "occurred_at"
            RetentionKind.SCALING_LOG -> "scaling_log" to "occurred_at"
            RetentionKind.FINISHED_JOB -> "jobs" to "finished_at"
            RetentionKind.ERASED_PUNISHMENT -> "punishments" to "erased_until"
            RetentionKind.ADDRESS -> "player_addresses" to "joined_at"
        }
}
