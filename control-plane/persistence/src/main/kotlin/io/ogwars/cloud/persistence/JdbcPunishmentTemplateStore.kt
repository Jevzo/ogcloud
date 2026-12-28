package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.punishment.PunishmentKind
import io.ogwars.cloud.domain.punishment.PunishmentTemplate
import io.ogwars.cloud.domain.store.NameTakenException
import io.ogwars.cloud.domain.store.PunishmentTemplateStore
import io.ogwars.cloud.domain.store.Revisioned
import io.ogwars.cloud.domain.store.StaleUpdateException
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.Duration
import java.util.UUID

@Repository
class JdbcPunishmentTemplateStore(
    private val jdbc: JdbcClient,
    private val json: JsonCodec,
    private val clock: Clock,
) : PunishmentTemplateStore {
    private val templateMapper =
        RowMapper { rs, _ ->
            val template =
                PunishmentTemplate(
                    rs.uuid("id"),
                    rs.getString("name"),
                    PunishmentKind.valueOf(rs.getString("kind")),
                    rs.getString("message"),
                    json.readTree(rs.getString("steps")).values().map { step ->
                        if (step.isNull) null else Duration.ofSeconds(step.asLong())
                    },
                )
            Revisioned(template, rs.getLong("version"))
        }

    override fun findAll(): List<Revisioned<PunishmentTemplate>> =
        jdbc.sql("select * from punishment_templates order by lower(name)").query(templateMapper).list()

    override fun find(id: UUID): Revisioned<PunishmentTemplate>? = one("id = ?", id)

    override fun findByName(name: String): Revisioned<PunishmentTemplate>? = one("lower(name) = lower(?)", name)

    private fun one(
        condition: String,
        value: Any,
    ) = jdbc
        .sql("select * from punishment_templates where $condition")
        .param(value)
        .query(templateMapper)
        .optional()
        .orElse(null)

    override fun create(template: PunishmentTemplate) {
        write(
            template,
            """
            insert into punishment_templates (id, name, kind, message, steps, created_at, updated_at)
            values (:id, :name, :kind, :message, cast(:steps as jsonb), :now, :now)
            """.trimIndent(),
        )
    }

    override fun update(
        expectedVersion: Long,
        template: PunishmentTemplate,
    ) {
        val updated =
            write(
                template,
                """
                update punishment_templates set name = :name, kind = :kind, message = :message,
                    steps = cast(:steps as jsonb), updated_at = :now, version = version + 1
                where id = :id and version = :expected
                """.trimIndent(),
                mapOf("expected" to expectedVersion),
            )
        if (updated == 0) {
            throw StaleUpdateException("Punishment template ${template.id} changed since version $expectedVersion")
        }
    }

    override fun delete(id: UUID) {
        jdbc.sql("delete from punishment_templates where id = ?").param(id).update()
    }

    private fun write(
        template: PunishmentTemplate,
        sql: String,
        more: Map<String, Any?> = emptyMap(),
    ): Int =
        try {
            jdbc
                .sql(sql)
                .params(columnsOf(template) + more)
                .update()
        } catch (e: DuplicateKeyException) {
            throw NameTakenException("There is a punishment template named ${template.name} already").apply {
                initCause(e)
            }
        }

    private fun columnsOf(template: PunishmentTemplate): Map<String, Any?> =
        mapOf(
            "id" to template.id,
            "name" to template.name,
            "kind" to template.kind.name,
            "message" to template.message,
            "steps" to json.write(template.steps.map { it?.toSeconds() }),
            "now" to clock.instant().toTimestamp(),
        )
}
