package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.scaling.ScalingAction
import io.ogwars.cloud.domain.scaling.ScalingLogEntry
import io.ogwars.cloud.domain.scaling.ScalingReason
import io.ogwars.cloud.domain.store.ScalingLogStore
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.util.UUID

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
                where id < :before ${if (groupId == null) "" else "and group_id = :group"}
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
