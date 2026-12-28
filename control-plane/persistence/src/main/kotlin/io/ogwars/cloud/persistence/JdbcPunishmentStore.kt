package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.punishment.Lift
import io.ogwars.cloud.domain.punishment.Moderator
import io.ogwars.cloud.domain.punishment.Punishment
import io.ogwars.cloud.domain.punishment.PunishmentFilter
import io.ogwars.cloud.domain.punishment.PunishmentKind
import io.ogwars.cloud.domain.punishment.Sentence
import io.ogwars.cloud.domain.punishment.TemplateStep
import io.ogwars.cloud.domain.store.ConflictException
import io.ogwars.cloud.domain.store.PunishmentStore
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.time.Instant
import java.util.UUID

@Repository
class JdbcPunishmentStore(
    private val jdbc: JdbcClient,
) : PunishmentStore {
    @Transactional
    override fun add(
        id: UUID,
        playerUuid: UUID,
        by: Moderator,
        at: Instant,
        templateId: UUID?,
        sentence: (earlier: List<Punishment>) -> Sentence,
    ): Punishment {
        // Two moderators at once take turns, so the second one sees what the first one gave.
        lockPlayer(playerUuid)
        find(id)?.let { return it }
        val ordered = sentence(templateId?.let { earlier(playerUuid, it) }.orEmpty())
        jdbc
            .sql(
                """
                insert into punishments (id, player_uuid, kind, reason, template_id, step, issued_at, issued_by,
                    issued_by_name, ends_at)
                values (:id, :player, :kind, :reason, :template, :step, :at, :by, :byName, :endsAt)
                """.trimIndent(),
            ).params(
                mapOf(
                    "id" to id,
                    "player" to playerUuid,
                    "kind" to ordered.kind.name,
                    "reason" to ordered.reason,
                    "template" to ordered.template?.templateId,
                    "step" to ordered.template?.step,
                    "at" to at.toTimestamp(),
                    "by" to by.actor.toString(),
                    "byName" to by.name,
                    "endsAt" to ordered.duration?.let { at.plus(it).toTimestamp() },
                ),
            ).update()
        if (ordered.kind != PunishmentKind.KICK) raiseVersion(playerUuid)
        return stored(id)
    }

    private fun lockPlayer(uuid: UUID) =
        jdbc
            .sql("select uuid from players where uuid = ? for update")
            .param(uuid)
            .query(UUID::class.java)
            .optional()
            .orElseThrow { NoSuchElementException("Player $uuid was never seen") }

    private fun earlier(
        playerUuid: UUID,
        templateId: UUID,
    ): List<Punishment> =
        jdbc
            .sql("$SELECT where p.player_uuid = ? and p.template_id = ? and p.lifted_at is null")
            .param(playerUuid)
            .param(templateId)
            .query(PUNISHMENT)
            .list()

    /** The player's profile holds their mute and ban, and nodes take only a newer one. */
    private fun raiseVersion(playerUuid: UUID) =
        jdbc.sql("update players set rank_version = rank_version + 1 where uuid = ?").param(playerUuid).update()

    override fun find(id: UUID): Punishment? =
        jdbc
            .sql("$SELECT where p.id = ?")
            .param(id)
            .query(PUNISHMENT)
            .optional()
            .orElse(null)

    private fun stored(id: UUID) = find(id) ?: throw NoSuchElementException("Punishment $id does not exist")

    override fun running(
        playerUuid: UUID,
        now: Instant,
    ): List<Punishment> =
        jdbc
            .sql("$SELECT where p.player_uuid = :player and $RUNNING order by p.id")
            .param("player", playerUuid)
            .param("now", now.toTimestamp())
            .query(PUNISHMENT)
            .list()

    @Transactional
    override fun lift(
        playerUuid: UUID,
        kind: PunishmentKind,
        by: Moderator,
        at: Instant,
    ): Int {
        val lifted =
            jdbc
                .sql(
                    """
                    update punishments p set lifted_at = :now, lifted_by = :by, lifted_by_name = :byName,
                        erased_until = case when erased_until is not null then cast(:now as timestamptz) end
                    where p.player_uuid = :player and p.kind = :kind and p.issued_at <= :now and $RUNNING
                    """.trimIndent(),
                ).param("player", playerUuid)
                .param("kind", kind.name)
                .param("now", at.toTimestamp())
                .param("by", by.actor.toString())
                .param("byName", by.name)
                .update()
        if (lifted == 0) return liftedBefore(playerUuid, kind, by, at)
        raiseVersion(playerUuid)
        return lifted
    }

    private fun liftedBefore(
        playerUuid: UUID,
        kind: PunishmentKind,
        by: Moderator,
        at: Instant,
    ): Int =
        jdbc
            .sql(
                """
                select count(*) from punishments
                where player_uuid = :player and kind = :kind and lifted_at = :at and lifted_by = :by
                """.trimIndent(),
            ).param("player", playerUuid)
            .param("kind", kind.name)
            .param("at", at.toTimestamp())
            .param("by", by.actor.toString())
            .query(Int::class.java)
            .single()

    @Transactional
    override fun shorten(
        id: UUID,
        endsAt: Instant,
        now: Instant,
    ): Punishment {
        val before = stored(id)
        val changed =
            jdbc
                .sql(
                    """
                    update punishments p set ends_at = :endsAt,
                        erased_until = case when erased_until is not null then cast(:endsAt as timestamptz) end
                    where p.id = :id and $RUNNING and (p.ends_at is null or p.ends_at > :endsAt)
                    """.trimIndent(),
                ).param("id", id)
                .param("endsAt", endsAt.toTimestamp())
                .param("now", now.toTimestamp())
                .update()
        if (changed == 0) throw ConflictException("Punishment #${before.number} is over by then already")
        raiseVersion(before.playerUuid)
        return stored(id)
    }

    override fun list(
        filter: PunishmentFilter,
        now: Instant,
        before: UUID?,
        limit: Int,
    ): List<Punishment> {
        val conditions = mutableListOf("p.id < :before")
        val params =
            mutableMapOf<String, Any>("before" to (before ?: MAX_ID), "limit" to limit, "now" to now.toTimestamp())
        filter.playerUuid?.let {
            conditions += "p.player_uuid = :player"
            params["player"] = it
        }
        filter.kind?.let {
            conditions += "p.kind = :kind"
            params["kind"] = it.name
        }
        filter.moderator?.let {
            conditions += ":moderator in (p.issued_by, p.lifted_by)"
            params["moderator"] = it.toString()
        }
        filter.running?.let { conditions += if (it) RUNNING else "not ($RUNNING)" }
        return jdbc
            .sql("$SELECT where ${conditions.joinToString(" and ")} order by p.id desc limit :limit")
            .params(params)
            .query(PUNISHMENT)
            .list()
    }

    @Transactional
    override fun erase(
        playerUuid: UUID,
        now: Instant,
    ): Int {
        val gone =
            jdbc
                .sql("delete from punishments p where p.player_uuid = :player and not ($RUNNING)")
                .param("player", playerUuid)
                .param("now", now.toTimestamp())
                .update()
        val kept =
            jdbc
                .sql("update punishments set erased_until = coalesce(ends_at, 'infinity') where player_uuid = ?")
                .param(playerUuid)
                .update()
        return gone + kept
    }

    private companion object {
        const val SELECT =
            """
            select p.*, pl.name as player_name, t.message as message from punishments p
            left join players pl on pl.uuid = p.player_uuid
            left join punishment_templates t on t.id = p.template_id
            """
        const val RUNNING = "p.kind <> 'KICK' and p.lifted_at is null and (p.ends_at is null or p.ends_at > :now)"

        val PUNISHMENT =
            RowMapper { rs, _ ->
                Punishment(
                    id = rs.uuid("id"),
                    number = rs.getLong("number"),
                    playerUuid = rs.uuid("player_uuid"),
                    playerName = rs.getString("player_name"),
                    kind = PunishmentKind.valueOf(rs.getString("kind")),
                    reason = rs.getString("reason"),
                    message = rs.getString("message"),
                    template = rs.uuidOrNull("template_id")?.let { TemplateStep(it, rs.getInt("step")) },
                    issuedAt = rs.instant("issued_at"),
                    issuedBy = rs.moderator("issued_by"),
                    endsAt = rs.instantOrNull("ends_at"),
                    lift = rs.instantOrNull("lifted_at")?.let { Lift(it, rs.moderator("lifted_by")) },
                )
            }

        fun ResultSet.moderator(column: String) = Moderator(Actor.parse(getString(column)), getString("${column}_name"))
    }
}
