package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.network.RoutingStrategy
import io.ogwars.cloud.domain.npc.Location
import io.ogwars.cloud.domain.npc.Npc
import io.ogwars.cloud.domain.npc.NpcAction
import io.ogwars.cloud.domain.npc.NpcSkin
import io.ogwars.cloud.domain.store.NpcStore
import io.ogwars.cloud.domain.store.Revisioned
import io.ogwars.cloud.domain.store.StaleUpdateException
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.Clock
import java.util.UUID

@Repository
class JdbcNpcStore(
    private val jdbc: JdbcClient,
    private val json: JsonCodec,
    private val clock: Clock,
) : NpcStore {
    private val npcMapper =
        RowMapper { rs, _ ->
            val npc =
                Npc(
                    id = rs.uuid("id"),
                    groupId = GroupId(rs.getString("group_id")),
                    location =
                        Location(
                            world = rs.getString("world"),
                            x = rs.getDouble("x"),
                            y = rs.getDouble("y"),
                            z = rs.getDouble("z"),
                            yaw = rs.getFloat("yaw"),
                            pitch = rs.getFloat("pitch"),
                        ),
                    title = rs.getString("title"),
                    subtitle = rs.getString("subtitle"),
                    skin = rs.getString("skin_texture")?.let { NpcSkin(it, rs.getString("skin_signature")) },
                    lookAtPlayers = rs.getBoolean("look_at_players"),
                    leftClick = rs.getString("left_click")?.let(::readAction),
                    rightClick = rs.getString("right_click")?.let(::readAction),
                )
            Revisioned(npc, rs.getLong("version"))
        }

    override fun findAll(): List<Revisioned<Npc>> =
        jdbc.sql("select * from npcs order by group_id, created_at").query(npcMapper).list()

    override fun findByGroup(groupId: GroupId): List<Revisioned<Npc>> =
        jdbc
            .sql("select * from npcs where group_id = :group order by created_at")
            .param("group", groupId.value)
            .query(npcMapper)
            .list()

    override fun find(id: UUID): Revisioned<Npc>? =
        jdbc
            .sql("select * from npcs where id = :id")
            .param("id", id)
            .query(npcMapper)
            .optional()
            .orElse(null)

    override fun create(npc: Npc) {
        jdbc
            .sql(
                """
                insert into npcs (id, group_id, world, x, y, z, yaw, pitch, title, subtitle, skin_texture,
                    skin_signature, look_at_players, left_click, right_click, created_at, updated_at)
                values (:id, :group, :world, :x, :y, :z, :yaw, :pitch, :title, :subtitle, :skinTexture,
                    :skinSignature, :lookAt, cast(:left as jsonb), cast(:right as jsonb), :now, :now)
                on conflict (id) do nothing
                """.trimIndent(),
            ).params(columnsOf(npc))
            .update()
    }

    override fun update(
        expectedVersion: Long,
        npc: Npc,
    ) {
        val updated =
            jdbc
                .sql(
                    """
                    update npcs set group_id = :group, world = :world, x = :x, y = :y, z = :z, yaw = :yaw,
                        pitch = :pitch, title = :title, subtitle = :subtitle, skin_texture = :skinTexture,
                        skin_signature = :skinSignature, look_at_players = :lookAt, left_click = cast(:left as jsonb),
                        right_click = cast(:right as jsonb), updated_at = :now, version = version + 1
                    where id = :id and version = :expected
                    """.trimIndent(),
                ).params(columnsOf(npc))
                .param("expected", expectedVersion)
                .update()
        if (updated == 0) throw StaleUpdateException("NPC ${npc.id} changed since version $expectedVersion")
    }

    private fun columnsOf(npc: Npc): Map<String, Any?> =
        mapOf(
            "id" to npc.id,
            "group" to npc.groupId.value,
            "world" to npc.location.world,
            "x" to npc.location.x,
            "y" to npc.location.y,
            "z" to npc.location.z,
            "yaw" to npc.location.yaw,
            "pitch" to npc.location.pitch,
            "title" to npc.title,
            "subtitle" to npc.subtitle,
            "skinTexture" to npc.skin?.texture,
            "skinSignature" to npc.skin?.signature,
            "lookAt" to npc.lookAtPlayers,
            "left" to npc.leftClick?.let(::writeAction),
            "right" to npc.rightClick?.let(::writeAction),
            "now" to clock.instant().toTimestamp(),
        )

    override fun delete(id: UUID) {
        jdbc.sql("delete from npcs where id = :id").param("id", id).update()
    }

    private fun writeAction(action: NpcAction): String =
        when (action) {
            is NpcAction.Transfer -> {
                json.write(
                    mapOf(
                        TRANSFER to
                            listOfNotNull(
                                "groupId" to action.groupId.value,
                                action.routingStrategy?.let {
                                    "routingStrategy" to
                                        it.name
                                },
                            ).toMap(),
                    ),
                )
            }
        }

    private fun readAction(text: String): NpcAction {
        val transfer = json.readTree(text).get(TRANSFER) ?: throw IllegalStateException("Unknown NPC action: $text")
        return NpcAction.Transfer(
            groupId = GroupId(transfer.get("groupId").asString()),
            routingStrategy = transfer.get("routingStrategy")?.asString()?.let(RoutingStrategy::valueOf),
        )
    }

    private companion object {
        const val TRANSFER = "transfer"
    }
}
