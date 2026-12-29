package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.moderation.CaseFile
import io.ogwars.cloud.domain.moderation.CaseFileType
import io.ogwars.cloud.domain.store.CaseFileStore
import io.ogwars.cloud.domain.store.ConflictException
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Repository
class JdbcCaseFileStore(
    private val jdbc: JdbcClient,
) : CaseFileStore {
    @Transactional
    override fun add(
        file: CaseFile,
        most: Int,
    ) {
        // Files of one case take turns, so two at once cannot both be the last one.
        jdbc
            .sql("select id from cases where id = ? for update")
            .param(file.caseId)
            .query(UUID::class.java)
            .optional()
            .orElseThrow { NoSuchElementException("Case ${file.caseId} does not exist") }
        if (list(file.caseId).size >= most) throw ConflictException("A case has at most $most files")
        jdbc
            .sql(
                """
                insert into case_files (id, case_id, name, type, size_bytes, added_at, added_by, added_by_name)
                values (:id, :case, :name, :type, :size, :at, :by, :byName)
                """.trimIndent(),
            ).params(
                mapOf(
                    "id" to file.id,
                    "case" to file.caseId,
                    "name" to file.name,
                    "type" to file.type.name,
                    "size" to file.sizeBytes,
                    "at" to file.addedAt.toTimestamp(),
                    "by" to file.addedBy.actor.toString(),
                    "byName" to file.addedBy.name,
                ),
            ).update()
    }

    override fun find(id: UUID): CaseFile? =
        jdbc
            .sql("select * from case_files where id = ?")
            .param(id)
            .query(FILE)
            .optional()
            .orElse(null)

    override fun list(caseId: UUID): List<CaseFile> = files("case_id = ?", caseId)

    override fun about(playerUuid: UUID): List<CaseFile> =
        files("case_id in (select id from cases where player_uuid = ?)", playerUuid)

    override fun addedBy(author: Actor): List<CaseFile> = files("added_by = ?", author.toString())

    private fun files(
        condition: String,
        value: Any,
    ): List<CaseFile> =
        jdbc
            .sql("select * from case_files where $condition order by id")
            .param(value)
            .query(FILE)
            .list()

    override fun known(ids: Collection<UUID>): Set<UUID> {
        if (ids.isEmpty()) return emptySet()
        return jdbc
            .sql("select id from case_files where id in (:ids)")
            .param("ids", ids)
            .query(UUID::class.java)
            .set()
            .filterNotNull()
            .toSet()
    }

    override fun delete(id: UUID): Boolean = jdbc.sql("delete from case_files where id = ?").param(id).update() > 0

    private companion object {
        val FILE =
            RowMapper { rs, _ ->
                CaseFile(
                    rs.uuid("id"),
                    rs.uuid("case_id"),
                    rs.getString("name"),
                    CaseFileType.valueOf(rs.getString("type")),
                    rs.getLong("size_bytes"),
                    rs.moderator("added_by"),
                    rs.instant("added_at"),
                )
            }
    }
}
