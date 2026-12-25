package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.audit.ActorType
import io.ogwars.cloud.domain.audit.AuditEntry
import io.ogwars.cloud.domain.audit.AuditFilter
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.privacy.Mentions
import io.ogwars.cloud.domain.retention.RetentionKind
import io.ogwars.cloud.domain.scaling.ScalingAction
import io.ogwars.cloud.domain.scaling.ScalingLogEntry
import io.ogwars.cloud.domain.scaling.ScalingReason
import io.ogwars.cloud.domain.store.AuditLogStore
import io.ogwars.cloud.domain.store.PseudonymStore
import io.ogwars.cloud.domain.store.RetentionStore
import io.ogwars.cloud.domain.store.ScalingLogStore
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.Instant
import java.util.UUID

@Repository
class JdbcAuditLogStore(
    private val jdbc: JdbcClient,
    private val json: JsonCodec,
) : AuditLogStore {
    override fun append(entry: AuditEntry) {
        jdbc
            .sql(
                """
                insert into audit_log (id, occurred_at, actor_type, actor_id, action, target_type, target_id, metadata)
                values (:id, :at, :actorType, :actorId, :action, :targetType, :targetId, cast(:metadata as jsonb))
                """.trimIndent(),
            ).param("id", entry.id)
            .param("at", entry.occurredAt.toTimestamp())
            .param("actorType", entry.actor.type.name)
            .param("actorId", entry.actor.id)
            .param("action", entry.action)
            .param("targetType", entry.targetType)
            .param("targetId", entry.targetId)
            .param("metadata", json.write(entry.metadata))
            .update()
    }

    override fun list(
        filter: AuditFilter,
        before: UUID?,
        limit: Int,
    ): List<AuditEntry> {
        val conditions = mutableListOf("id < :before")
        val params = mutableMapOf<String, Any>("before" to (before ?: MAX_ID), "limit" to limit)

        fun match(
            condition: String,
            vararg values: Pair<String, Any?>,
        ) {
            if (values.any { it.second == null }) return
            conditions += condition
            values.forEach { (name, value) -> params[name] = requireNotNull(value) }
        }
        match(
            "actor_type = :actorType and actor_id = :actorId",
            "actorType" to filter.actor?.type?.name,
            "actorId" to filter.actor?.id,
        )
        match("action = :action", "action" to filter.action)
        match("target_type = :targetType", "targetType" to filter.targetType)
        match("target_id = :targetId", "targetId" to filter.targetId)
        match("occurred_at >= :from", "from" to filter.from?.toTimestamp())
        match("occurred_at < :until", "until" to filter.until?.toTimestamp())
        return jdbc
            .sql("select * from audit_log where ${conditions.joinToString(" and ")} order by id desc limit :limit")
            .params(params)
            .query(auditEntry)
            .list()
    }

    override fun about(
        identifier: String,
        names: Set<String>,
    ): List<AuditEntry> {
        val person = Mentions(identifier, names)
        return jdbc
            .sql(
                """
                select * from audit_log
                where target_id = :id or (actor_type in ($PERSONS) and actor_id = :id) or $HOLDS_A_TERM
                order by id desc
                """.trimIndent(),
            ).param("id", identifier)
            .param("terms", person.terms)
            .query(auditEntry)
            .list()
            .filter { entry ->
                identifier in listOf(entry.targetId, entry.actor.id) || entry.metadata.values.any(person::isIn)
            }
    }

    private val auditEntry =
        RowMapper { rs, _ ->
            AuditEntry(
                id = rs.uuid("id"),
                occurredAt = rs.instant("occurred_at"),
                actor = Actor(ActorType.valueOf(rs.getString("actor_type")), rs.getString("actor_id")),
                action = rs.getString("action"),
                targetType = rs.getString("target_type"),
                targetId = rs.getString("target_id"),
                metadata = json.readStringMap(rs.getString("metadata")),
            )
        }
}

/** Narrows the entries down for [Mentions], which knows whole words. */
private const val HOLDS_A_TERM =
    "exists (select 1 from jsonb_each_text(metadata) held, unnest(array[:terms]::text[]) term " +
        "where position(lower(term) in lower(held.value)) > 0)"

/** Audit entries, job and template authors are the records that name people (D-0049). */
@Repository
class JdbcPseudonymStore(
    private val jdbc: JdbcClient,
    private val json: JsonCodec,
) : PseudonymStore {
    override fun pseudonymise(
        identifier: String,
        pseudonym: String,
        names: Set<String>,
    ): Int {
        val actors =
            Actor.PERSON_TYPES.associate {
                "${it.name.lowercase()}:$identifier" to
                    "${it.name.lowercase()}:$pseudonym"
            }
        var changed =
            update(
                "update audit_log set actor_id = :pseudonym where actor_type in ($PERSONS) and actor_id = :id",
                identifier,
                pseudonym,
            ) +
                update("update audit_log set target_id = :pseudonym where target_id = :id", identifier, pseudonym) +
                replaceMentions(Mentions(identifier, names), pseudonym)
        actors.forEach { (actor, replacement) ->
            changed += update("update jobs set created_by = :pseudonym where created_by = :id", actor, replacement)
            changed +=
                update(
                    "update template_versions set created_by = :pseudonym where created_by = :id",
                    actor,
                    replacement,
                )
        }
        return changed
    }

    private fun replaceMentions(
        person: Mentions,
        pseudonym: String,
    ): Int =
        jdbc
            .sql("select id, metadata from audit_log where $HOLDS_A_TERM")
            .param("terms", person.terms)
            .query { rs, _ -> rs.uuid("id") to json.readStringMap(rs.getString("metadata")) }
            .list()
            .filter { (_, held) -> held.values.any(person::isIn) }
            .sumOf { (id, held) ->
                jdbc
                    .sql("update audit_log set metadata = cast(:metadata as jsonb) where id = :id")
                    .param("id", id)
                    .param("metadata", json.write(held.mapValues { (_, text) -> person.replaceIn(text, pseudonym) }))
                    .update()
            }

    private fun update(
        sql: String,
        identifier: String,
        pseudonym: String,
    ) = jdbc
        .sql(sql)
        .param("id", identifier)
        .param("pseudonym", pseudonym)
        .update()
}

private val PERSONS = Actor.PERSON_TYPES.joinToString { "'${it.name}'" }

@Repository
class JdbcScalingLogStore(
    private val jdbc: JdbcClient,
) : ScalingLogStore {
    override fun append(entry: ScalingLogEntry) {
        jdbc
            .sql(
                """
                insert into scaling_log (id, occurred_at, group_id, action, server_id, reason)
                values (:id, :at, :group, :action, :server, :reason)
                """.trimIndent(),
            ).param("id", entry.id)
            .param("at", entry.occurredAt.toTimestamp())
            .param("group", entry.groupId.value)
            .param("action", entry.action.name)
            .param("server", entry.serverId)
            .param("reason", entry.reason.name)
            .update()
    }

    override fun list(
        groupId: GroupId?,
        before: UUID?,
        limit: Int,
    ): List<ScalingLogEntry> =
        jdbc
            .sql(
                """
                select * from scaling_log
                where id < :before and (cast(:group as text) is null or group_id = :group)
                order by id desc limit :limit
                """.trimIndent(),
            ).param("before", before ?: MAX_ID)
            .param("group", groupId?.value)
            .param("limit", limit)
            .query { rs, _ ->
                ScalingLogEntry(
                    id = rs.uuid("id"),
                    occurredAt = rs.instant("occurred_at"),
                    groupId = GroupId(rs.getString("group_id")),
                    action = ScalingAction.valueOf(rs.getString("action")),
                    serverId = rs.uuidOrNull("server_id"),
                    reason = ScalingReason.valueOf(rs.getString("reason")),
                )
            }.list()
}

@Repository
class JdbcRetentionStore(
    private val jdbc: JdbcClient,
) : RetentionStore {
    override val kinds: Set<RetentionKind> get() = targets.keys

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
            .sql("delete from $table where id in (select id from $table where $column < :cutoff limit :limit)")
            .param("cutoff", cutoff.toTimestamp())
            .param("limit", limit)
            .update()
    }

    private fun target(kind: RetentionKind) =
        targets[kind] ?: throw UnsupportedOperationException("No table holds $kind yet")

    private companion object {
        // Credentials (tokens, OTPs, push registrations) join with their own tables in later migrations.
        val targets: Map<RetentionKind, Pair<String, String>> =
            mapOf(
                RetentionKind.AUDIT_LOG to ("audit_log" to "occurred_at"),
                RetentionKind.SCALING_LOG to ("scaling_log" to "occurred_at"),
                RetentionKind.FINISHED_JOB to ("jobs" to "finished_at"),
            )
    }
}
