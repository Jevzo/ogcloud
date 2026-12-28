package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.network.RoutingStrategy
import io.ogwars.cloud.domain.portal.Portal
import io.ogwars.cloud.domain.portal.PortalPlace
import io.ogwars.cloud.domain.portal.PortalTarget
import io.ogwars.cloud.domain.store.NameTakenException
import io.ogwars.cloud.domain.store.PortalStore
import io.ogwars.cloud.domain.store.Revisioned
import io.ogwars.cloud.domain.store.StaleUpdateException
import io.ogwars.cloud.text.PortalKind
import io.ogwars.cloud.text.PortalShape
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.Clock
import java.util.UUID

@Repository
class JdbcPortalStore(
    private val jdbc: JdbcClient,
    private val clock: Clock,
) : PortalStore {
    private val portalMapper =
        RowMapper { rs, _ ->
            val place =
                PortalPlace(
                    PortalKind.valueOf(rs.getString("kind")),
                    rs.getString("world"),
                    rs.getInt("x"),
                    rs.getInt("y"),
                    rs.getInt("z"),
                    PortalShape(rs.getString("shape").lines()),
                )
            val target =
                PortalTarget(
                    GroupId(rs.getString("target_group_id")),
                    rs.getString("routing_strategy")?.let(RoutingStrategy::valueOf),
                )
            val portal = Portal(rs.uuid("id"), GroupId(rs.getString("group_id")), rs.getString("name"), place, target)
            Revisioned(portal, rs.getLong("version"))
        }

    override fun findAll(): List<Revisioned<Portal>> =
        jdbc.sql("select * from portals order by group_id, lower(name)").query(portalMapper).list()

    override fun findByGroup(groupId: GroupId): List<Revisioned<Portal>> =
        jdbc
            .sql("select * from portals where group_id = ? order by lower(name)")
            .param(groupId.value)
            .query(portalMapper)
            .list()

    override fun find(id: UUID): Revisioned<Portal>? =
        jdbc
            .sql("select * from portals where id = ?")
            .param(id)
            .query(portalMapper)
            .optional()
            .orElse(null)

    override fun create(portal: Portal) {
        write(
            portal,
            """
            insert into portals (id, group_id, name, kind, world, x, y, z, shape, target_group_id, routing_strategy,
                created_at, updated_at)
            values (:id, :group, :name, :kind, :world, :x, :y, :z, :shape, :target, :routing, :now, :now)
            on conflict (id) do nothing
            """.trimIndent(),
        )
    }

    override fun update(
        expectedVersion: Long,
        portal: Portal,
    ) {
        val updated =
            write(
                portal,
                """
                update portals set name = :name, kind = :kind, world = :world, x = :x, y = :y, z = :z, shape = :shape,
                    target_group_id = :target, routing_strategy = :routing, updated_at = :now, version = version + 1
                where id = :id and group_id = :group and version = :expected
                """.trimIndent(),
                mapOf("expected" to expectedVersion),
            )
        if (updated == 0) throw StaleUpdateException("Portal ${portal.id} changed since version $expectedVersion")
    }

    override fun delete(id: UUID) {
        jdbc.sql("delete from portals where id = ?").param(id).update()
    }

    private fun write(
        portal: Portal,
        sql: String,
        more: Map<String, Any?> = emptyMap(),
    ): Int =
        try {
            jdbc
                .sql(sql)
                .params(columnsOf(portal) + more)
                .update()
        } catch (e: DuplicateKeyException) {
            val message = "Group ${portal.groupId} already has a portal named ${portal.name}"
            throw NameTakenException(message).apply { initCause(e) }
        }

    private fun columnsOf(portal: Portal): Map<String, Any?> =
        mapOf(
            "id" to portal.id,
            "group" to portal.groupId.value,
            "name" to portal.name,
            "kind" to portal.place.kind.name,
            "world" to portal.place.world,
            "x" to portal.place.x,
            "y" to portal.place.y,
            "z" to portal.place.z,
            "shape" to
                portal.place.shape.rows
                    .joinToString("\n"),
            "target" to portal.target.groupId.value,
            "routing" to portal.target.routingStrategy?.name,
            "now" to clock.instant().toTimestamp(),
        )
}
