package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.audit.ActorType
import io.ogwars.cloud.domain.audit.AuditEntry
import io.ogwars.cloud.domain.audit.AuditFilter
import io.ogwars.cloud.domain.privacy.Mentions
import io.ogwars.cloud.domain.privacy.Person
import io.ogwars.cloud.domain.store.AuditLogStore
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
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
                on conflict (id) do nothing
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
        match(NOT_ABOUT, "keptFrom" to filter.keptFrom?.toString())
        return jdbc
            .sql("select * from audit_log where ${conditions.joinToString(" and ")} order by id desc limit :limit")
            .params(params)
            .query(auditEntry)
            .list()
    }

    override fun about(person: Person): List<AuditEntry> {
        val mentions = Mentions(person)
        return jdbc
            .sql(
                """
                select * from audit_log
                where target_id = :id or (actor_type in ($PERSONS) and actor_id = :id) or $HOLDS_A_TERM
                order by id desc
                """.trimIndent(),
            ).param("id", person.identifier)
            .param("terms", mentions.terms)
            .query(auditEntry)
            .list()
            .filter { entry ->
                person.identifier in listOf(entry.targetId, entry.actor.id) ||
                    mentions.areIn(entry.metadata, entry.occurredAt)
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

    private companion object {
        /** A case that is gone is known by the entry of its end. */
        val NOT_ABOUT =
            """
            not (target_type = 'cases' and (
                exists (select 1 from cases c
                    where c.player_uuid = cast(:keptFrom as uuid) and cast(c.id as text) = audit_log.target_id)
                or exists (select 1 from audit_log ended
                    where ended.target_type = 'cases' and ended.target_id = audit_log.target_id
                        and ended.metadata ->> '${AuditFilter.PLAYER}' = :keptFrom)))
            and not (target_id = :keptFrom and action like '%/notes%')
            """.trimIndent()
    }
}
