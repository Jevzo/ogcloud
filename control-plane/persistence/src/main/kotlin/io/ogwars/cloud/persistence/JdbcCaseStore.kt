package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.moderation.Case
import io.ogwars.cloud.domain.moderation.CaseClosing
import io.ogwars.cloud.domain.moderation.CaseComment
import io.ogwars.cloud.domain.moderation.CaseFilter
import io.ogwars.cloud.domain.moderation.CaseHolder
import io.ogwars.cloud.domain.moderation.CaseOutcome
import io.ogwars.cloud.domain.moderation.CaseReport
import io.ogwars.cloud.domain.moderation.CaseState
import io.ogwars.cloud.domain.moderation.ChatLine
import io.ogwars.cloud.domain.moderation.MAX_PLUGIN_REPORTS
import io.ogwars.cloud.domain.store.AlreadyReportedException
import io.ogwars.cloud.domain.store.CaseStore
import io.ogwars.cloud.domain.store.ChatWanted
import io.ogwars.cloud.domain.store.Held
import io.ogwars.cloud.domain.store.NewReport
import io.ogwars.cloud.domain.store.ReportOutcome
import io.ogwars.cloud.domain.store.StaleUpdateException
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

@Repository
class JdbcCaseStore(
    private val jdbc: JdbcClient,
) : CaseStore {
    @Transactional
    override fun report(
        caseId: UUID,
        playerUuid: UUID,
        report: NewReport,
    ): Case {
        // Two reports at once take turns, so the second one joins the case of the first.
        lockPlayer(jdbc, playerUuid)
        findByReport(report.id)?.let { return it }
        // Whoever closes it waits for this, or has closed it already and it is no longer found.
        val case = one("$OPEN_ABOUT for update of c", playerUuid) ?: opened(caseId, playerUuid, report.at)
        report.pluginGroup?.let { requireNews(case, it, report.reason) }
        val added =
            jdbc
                .sql(
                    """
                    insert into case_reports
                        (id, case_id, reporter_uuid, reason, reported_at, server_id, held_back, plugin_group)
                    values (:id, :case, :reporter, :reason, :at, :server, :heldBack, :pluginGroup)
                    on conflict do nothing
                    """.trimIndent(),
                ).param("id", report.id)
                .param("case", case.id)
                .param("reporter", report.reporter)
                .param("reason", report.reason)
                .param("at", report.at.toTimestamp())
                .param("server", report.serverId)
                .param("heldBack", report.heldBack)
                .param("pluginGroup", report.pluginGroup)
                .update()
        if (added == 0) throw AlreadyReportedException("${case.playerName} was reported for this already")
        return stored(case.id)
    }

    /** Checked here and not by an index, since an erasure may make two reasons that named somebody the same. */
    private fun requireNews(
        case: Case,
        pluginGroup: String,
        reason: String,
    ) {
        val told =
            jdbc
                .sql("select reason from case_reports where case_id = ? and plugin_group = ?")
                .params(case.id, pluginGroup)
                .query(String::class.java)
                .list()
        if (reason in told || told.size >= MAX_PLUGIN_REPORTS) {
            throw AlreadyReportedException(
                "Plugins on $pluginGroup reported ${case.playerName} for this or enough else",
            )
        }
    }

    private fun opened(
        id: UUID,
        playerUuid: UUID,
        at: Instant,
    ): Case {
        jdbc
            .sql("insert into cases (id, player_uuid, opened_at) values (?, ?, ?)")
            .params(id, playerUuid, at.toTimestamp())
            .update()
        return stored(id)
    }

    override fun countReports(
        reporter: UUID,
        since: Instant,
    ): Int =
        jdbc
            .sql("select count(*) from case_reports where reporter_uuid = ? and reported_at > ?")
            .params(reporter, since.toTimestamp())
            .query(Int::class.java)
            .single()

    override fun find(id: UUID): Case? = one("$SELECT where c.id = ?", id)

    override fun findByNumber(number: Long): Case? = one("$SELECT where c.number = ?", number)

    override fun findByReport(reportId: UUID): Case? =
        one("$SELECT where c.id = (select case_id from case_reports where id = ?)", reportId)

    override fun openAbout(playerUuid: UUID): Case? = one(OPEN_ABOUT, playerUuid)

    private fun one(
        sql: String,
        value: Any,
    ): Case? =
        jdbc
            .sql(sql)
            .param(value)
            .query(CASE)
            .optional()
            .orElse(null)

    private fun stored(id: UUID) = find(id) ?: throw NoSuchElementException("Case $id does not exist")

    override fun list(
        filter: CaseFilter,
        before: UUID?,
        limit: Int,
    ): List<Case> {
        val (conditions, params) = narrowed(filter)
        return jdbc
            .sql("$SELECT where $conditions and c.id < :before order by c.id desc limit :limit")
            .params(params + mapOf("before" to (before ?: MAX_ID), "limit" to limit))
            .query(CASE)
            .list()
    }

    override fun count(filter: CaseFilter): Int {
        val (conditions, params) = narrowed(filter)
        return jdbc
            .sql("select count(*) from cases c join players pl on pl.uuid = c.player_uuid where $conditions")
            .params(params)
            .query(Int::class.java)
            .single()
    }

    private fun narrowed(filter: CaseFilter): Pair<String, Map<String, Any>> {
        val states = filter.states.joinToString(" or ") { "(${it.condition})" }
        val conditions = mutableListOf(if (states.isEmpty()) "false" else "($states)")
        val params = mutableMapOf<String, Any>()

        fun narrow(
            condition: String,
            name: String,
            value: Any?,
        ) {
            if (value == null) return
            conditions += condition
            params[name] = value
        }
        narrow("c.player_uuid = :player", "player", filter.playerUuid)
        narrow("c.player_uuid <> :notAbout", "notAbout", filter.notAbout)
        narrow("lower(pl.name) like :name escape '\\'", "name", filter.namePrefix?.let { likePrefix(it.lowercase()) })
        narrow("c.closed_by = :closer", "closer", filter.closedBy?.toString())
        filter.heldBy?.let { holder ->
            val same = listOfNotNull("c.taken_by = :holder", holder.player?.let { "c.taken_by_player = :holderPlayer" })
            narrow(same.joinToString(" or ", "(", ")"), "holder", holder.who.actor.toString())
            holder.player?.let { params["holderPlayer"] = it }
        }
        return conditions.joinToString(" and ") to params
    }

    override fun hold(
        id: UUID,
        expectedVersion: Long,
        holder: CaseHolder?,
        at: Instant,
    ): Case =
        changed(
            id,
            expectedVersion,
            """
            taken_by = :by, taken_by_name = :byName, taken_by_player = :player, taken_at = :at, holder_seen_at = :at
            """.trimIndent(),
            mapOf(
                "by" to holder?.who?.actor?.toString(),
                "byName" to holder?.who?.name,
                "player" to holder?.player,
                "at" to holder?.let { at.toTimestamp() },
            ),
        )

    override fun close(
        id: UUID,
        expectedVersion: Long,
        closing: CaseClosing,
    ): Case =
        changed(
            id,
            expectedVersion,
            """
            closed_at = :at, closed_by = :by, closed_by_name = :byName, outcome = :outcome, taken_by = null,
            taken_by_name = null, taken_by_player = null, taken_at = null, holder_seen_at = null
            """.trimIndent(),
            mapOf(
                "at" to closing.at.toTimestamp(),
                "by" to closing.by.actor.toString(),
                "byName" to closing.by.name,
                "outcome" to closing.outcome.name,
            ),
        )

    private fun changed(
        id: UUID,
        expectedVersion: Long,
        sets: String,
        params: Map<String, Any?>,
    ): Case {
        val updated =
            jdbc
                .sql(
                    "update cases set $sets, version = version + 1 " +
                        "where id = :id and version = :expected and closed_at is null",
                ).params(params + mapOf("id" to id, "expected" to expectedVersion))
                .update()
        if (updated == 0) throw StaleUpdateException("Case $id changed since version $expectedVersion")
        return stored(id)
    }

    override fun delete(id: UUID): Boolean = jdbc.sql("delete from cases where id = ?").param(id).update() > 0

    override fun reports(caseId: UUID): List<CaseReport> = reports("r.case_id = ?", caseId)

    override fun reportsBy(reporter: UUID): List<CaseReport> = reports("r.reporter_uuid = ?", reporter)

    override fun heldBackOf(playerUuid: UUID): List<CaseReport> =
        reports("r.held_back is not null and r.case_id in (select id from cases where player_uuid = ?)", playerUuid)

    private fun reports(
        condition: String,
        value: UUID,
    ): List<CaseReport> =
        jdbc
            .sql(
                """
                select r.*, pl.name as reporter_name from case_reports r
                left join players pl on pl.uuid = r.reporter_uuid
                where $condition order by r.reported_at, r.id
                """.trimIndent(),
            ).param(value)
            .query { rs, _ ->
                CaseReport(
                    rs.uuid("id"),
                    rs.uuid("case_id"),
                    rs.uuidOrNull("reporter_uuid"),
                    rs.getString("reporter_name"),
                    rs.getString("reason"),
                    rs.instant("reported_at"),
                    rs.instantOrNull("chat_added_at") != null,
                    rs.getString("held_back"),
                    rs.getString("plugin_group"),
                )
            }.list()

    override fun addComment(comment: CaseComment): CaseComment =
        jdbc
            .sql(
                """
                insert into case_comments (id, case_id, text, written_at, written_by, written_by_name)
                select :id, id, :text, :at, :by, :byName from cases where id = :case
                returning *
                """.trimIndent(),
            ).params(
                mapOf(
                    "id" to comment.id,
                    "case" to comment.caseId,
                    "text" to comment.text,
                    "at" to comment.writtenAt.toTimestamp(),
                    "by" to comment.writtenBy.actor.toString(),
                    "byName" to comment.writtenBy.name,
                ),
            ).query(COMMENT)
            .optional()
            .orElseThrow { NoSuchElementException("Case ${comment.caseId} does not exist") }

    override fun comments(caseId: UUID): List<CaseComment> = comments("case_id = ?", caseId)

    override fun commentsAbout(playerUuid: UUID): List<CaseComment> =
        comments("case_id in (select id from cases where player_uuid = ?)", playerUuid)

    override fun commentsBy(author: Actor): List<CaseComment> = comments("written_by = ?", author.toString())

    private fun comments(
        condition: String,
        value: Any,
    ): List<CaseComment> =
        jdbc
            .sql("select * from case_comments where $condition order by id")
            .param(value)
            .query(COMMENT)
            .list()

    override fun deleteComment(
        caseId: UUID,
        id: UUID,
    ): Boolean =
        jdbc
            .sql("delete from case_comments where case_id = ? and id = ?")
            .params(caseId, id)
            .update() > 0

    override fun chat(caseId: UUID): List<ChatLine> = chat("l.case_id = :id", "r.name", caseId)

    // Two cases may hold the same line, of which the one that names both comes first.
    override fun chatOf(playerUuid: UUID): List<ChatLine> =
        chat(
            "l.player_uuid = :id or (l.recipient_uuid = :id and c.player_uuid <> :id)",
            "case when c.player_uuid <> :id then r.name end",
            playerUuid,
        ).distinctBy { it.id }

    private fun chat(
        condition: String,
        recipient: String,
        id: UUID,
    ): List<ChatLine> =
        jdbc
            .sql(
                """
                select l.*, pl.name as player_name, $recipient as recipient_name from case_chat l
                join cases c on c.id = l.case_id
                join players pl on pl.uuid = l.player_uuid
                left join players r on r.uuid = l.recipient_uuid
                where $condition order by l.said_at, l.id, recipient_name nulls last
                """.trimIndent(),
            ).param("id", id)
            .query { rs, _ ->
                ChatLine(
                    rs.uuid("id"),
                    rs.uuid("player_uuid"),
                    rs.getString("player_name"),
                    rs.getString("server_name"),
                    if (rs.getBoolean("private")) rs.getString("recipient_name").orEmpty() else null,
                    rs.getString("text"),
                    rs.instant("said_at"),
                )
            }.list()

    override fun reportsWithoutChat(before: Instant): List<ChatWanted> =
        jdbc
            .sql(
                """
                select r.*, c.player_uuid, pl.name as player_name, rep.name as reporter_name
                from case_reports r join cases c on c.id = r.case_id join players pl on pl.uuid = c.player_uuid
                left join players rep on rep.uuid = r.reporter_uuid
                where (r.chat_added_at is null and r.reported_at < :before)
                    or (r.chat_added_at - r.reported_at < interval '1 minute'
                        and r.reported_at < :aMinuteBefore)
                order by r.reporter_uuid is null, r.reported_at
                """.trimIndent(),
            ).param("before", before.toTimestamp())
            .param("aMinuteBefore", before.minusSeconds(60).toTimestamp())
            .query { rs, _ ->
                ChatWanted(
                    rs.uuid("id"),
                    rs.uuid("case_id"),
                    rs.instant("reported_at"),
                    rs.uuid("player_uuid"),
                    rs.getString("player_name"),
                    rs.uuidOrNull("server_id"),
                    rs.getString("reporter_name"),
                )
            }.list()

    @Transactional
    override fun addChat(
        report: ChatWanted,
        lines: Collection<ChatLine>,
        at: Instant,
    ) {
        lines.forEach { line ->
            // Whoever left the record meanwhile was erased, and so are their lines.
            jdbc
                .sql(
                    """
                    insert into case_chat (id, case_id, server_name, player_uuid, private, recipient_uuid, text, said_at)
                    select :id, c.id, :server, pl.uuid, :private,
                        (select uuid from players where lower(name) = lower(:recipient) order by last_seen_at desc limit 1),
                        :text, :at
                    from cases c, players pl where c.id = :case and pl.uuid = :player
                    on conflict do nothing
                    """.trimIndent(),
                ).params(
                    mapOf(
                        "id" to line.id,
                        "case" to report.caseId,
                        "server" to line.serverName,
                        "player" to line.playerUuid,
                        "private" to (line.recipientName != null),
                        "recipient" to line.recipientName,
                        "text" to line.text,
                        "at" to line.saidAt.toTimestamp(),
                    ),
                ).update()
        }
        jdbc
            .sql("update case_reports set chat_added_at = ? where id = ?")
            .params(at.toTimestamp(), report.reportId)
            .update()
    }

    override fun held(): List<Held> =
        jdbc
            .sql("$SELECT where c.taken_by is not null order by c.id")
            .query { rs, row -> Held(checkNotNull(CASE.mapRow(rs, row)), rs.instant("holder_seen_at")) }
            .list()

    override fun holdersSeen(
        ids: Collection<UUID>,
        at: Instant,
    ) {
        if (ids.isEmpty()) return
        jdbc
            .sql("update cases set holder_seen_at = :at where id in (:ids) and taken_by is not null")
            .param("at", at.toTimestamp())
            .param("ids", ids)
            .update()
    }

    override fun untold(reporter: UUID): List<ReportOutcome> =
        jdbc
            .sql(
                """
                select r.id, pl.name as player_name, c.outcome from case_reports r
                join cases c on c.id = r.case_id join players pl on pl.uuid = c.player_uuid
                where r.reporter_uuid = ? and r.told_at is null and c.closed_at is not null order by r.reported_at
                """.trimIndent(),
            ).param(reporter)
            .query { rs, _ ->
                ReportOutcome(rs.uuid("id"), rs.getString("player_name"), CaseOutcome.valueOf(rs.getString("outcome")))
            }.list()

    override fun told(
        reports: Collection<UUID>,
        at: Instant,
    ) {
        if (reports.isEmpty()) return
        jdbc
            .sql("update case_reports set told_at = :at where id in (:ids)")
            .param("at", at.toTimestamp())
            .param("ids", reports)
            .update()
    }

    private companion object {
        const val SELECT =
            """
            select c.*, pl.name as player_name, r.reports, r.reasons from cases c
            join players pl on pl.uuid = c.player_uuid
            cross join lateral (
                select count(*) as reports,
                    array(
                        select reason from case_reports where case_id = c.id group by reason order by min(reported_at), reason
                    ) as reasons
                from case_reports where case_id = c.id
            ) r
            """

        const val OPEN_ABOUT = "$SELECT where c.player_uuid = ? and c.closed_at is null"

        val CaseState.condition: String
            get() =
                when (this) {
                    CaseState.OPEN -> "c.closed_at is null and c.taken_by is null"
                    CaseState.TAKEN -> "c.taken_by is not null"
                    CaseState.CLOSED -> "c.closed_at is not null"
                }

        val CASE =
            RowMapper { rs, _ ->
                Case(
                    id = rs.uuid("id"),
                    number = rs.getLong("number"),
                    openedAt = rs.instant("opened_at"),
                    playerUuid = rs.uuid("player_uuid"),
                    playerName = rs.getString("player_name"),
                    holder =
                        rs.getString("taken_by")?.let {
                            CaseHolder(rs.moderator("taken_by"), rs.uuidOrNull("taken_by_player"))
                        },
                    takenAt = rs.instantOrNull("taken_at"),
                    closing =
                        rs.instantOrNull("closed_at")?.let {
                            CaseClosing(it, rs.moderator("closed_by"), CaseOutcome.valueOf(rs.getString("outcome")))
                        },
                    reports = rs.getInt("reports"),
                    reasons = (rs.getArray("reasons").array as Array<*>).map { it.toString() },
                    version = rs.getLong("version"),
                )
            }

        val COMMENT =
            RowMapper { rs, _ ->
                CaseComment(
                    rs.uuid("id"),
                    rs.uuid("case_id"),
                    rs.getString("text"),
                    rs.moderator("written_by"),
                    rs.instant("written_at"),
                )
            }
    }
}
