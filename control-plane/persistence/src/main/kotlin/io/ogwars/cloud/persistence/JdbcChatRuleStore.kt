package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.moderation.ChatCheck
import io.ogwars.cloud.domain.moderation.ChatRule
import io.ogwars.cloud.domain.moderation.RulePunishment
import io.ogwars.cloud.domain.store.ChatRuleStore
import io.ogwars.cloud.domain.store.NameTakenException
import io.ogwars.cloud.domain.store.Revisioned
import io.ogwars.cloud.domain.store.StaleUpdateException
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import tools.jackson.databind.JsonNode
import java.time.Clock
import java.time.Duration
import java.util.UUID

@Repository
class JdbcChatRuleStore(
    private val jdbc: JdbcClient,
    private val json: JsonCodec,
    private val clock: Clock,
) : ChatRuleStore {
    private val ruleMapper =
        RowMapper { rs, _ ->
            val punishment =
                rs.uuidOrNull("template_id")?.let {
                    RulePunishment(it, rs.getInt("hits"), Duration.ofSeconds(rs.getLong("hits_within_seconds")))
                }
            val rule =
                ChatRule(
                    rs.uuid("id"),
                    rs.getString("name"),
                    rs.getBoolean("enabled"),
                    Kind.valueOf(rs.getString("kind")).read(json.readTree(rs.getString("settings"))),
                    punishment,
                )
            Revisioned(rule, rs.getLong("version"))
        }

    override fun findAll(): List<Revisioned<ChatRule>> =
        jdbc.sql("select * from chat_rules order by lower(name)").query(ruleMapper).list()

    override fun find(id: UUID): Revisioned<ChatRule>? =
        jdbc
            .sql("select * from chat_rules where id = ?")
            .param(id)
            .query(ruleMapper)
            .optional()
            .orElse(null)

    override fun create(rule: ChatRule) {
        write(
            rule,
            """
            insert into chat_rules (id, name, enabled, kind, settings, template_id, hits, hits_within_seconds,
                created_at, updated_at)
            values (:id, :name, :enabled, :kind, cast(:settings as jsonb), :template, :hits, :within, :now, :now)
            """.trimIndent(),
        )
    }

    override fun update(
        expectedVersion: Long,
        rule: ChatRule,
    ) {
        val updated =
            write(
                rule,
                """
                update chat_rules set name = :name, enabled = :enabled, kind = :kind,
                    settings = cast(:settings as jsonb), template_id = :template, hits = :hits,
                    hits_within_seconds = :within, updated_at = :now, version = version + 1
                where id = :id and version = :expected
                """.trimIndent(),
                mapOf("expected" to expectedVersion),
            )
        if (updated == 0) throw StaleUpdateException("Chat rule ${rule.id} changed since version $expectedVersion")
    }

    override fun delete(id: UUID) {
        jdbc.sql("delete from chat_rules where id = ?").param(id).update()
    }

    private fun write(
        rule: ChatRule,
        sql: String,
        more: Map<String, Any?> = emptyMap(),
    ): Int =
        try {
            jdbc
                .sql(sql)
                .params(columnsOf(rule) + more)
                .update()
        } catch (e: DuplicateKeyException) {
            throw NameTakenException("There is a chat rule named ${rule.name} already").apply { initCause(e) }
        }

    private fun columnsOf(rule: ChatRule): Map<String, Any?> {
        val (kind, settings) =
            when (val check = rule.check) {
                is ChatCheck.Words -> Kind.WORDS to mapOf(WORDS to check.words)
                is ChatCheck.Links -> Kind.LINKS to mapOf(ALLOWED to check.allowed)
                is ChatCheck.Repeats -> Kind.REPEATS to mapOf(SECONDS to check.within.toSeconds())
                is ChatCheck.Capitals -> Kind.CAPITALS to mapOf(PERCENT to check.percent, LETTERS to check.letters)
            }
        return mapOf(
            "id" to rule.id,
            "name" to rule.name,
            "enabled" to rule.enabled,
            "kind" to kind.name,
            "settings" to json.write(settings),
            "template" to rule.punishment?.templateId,
            "hits" to rule.punishment?.hits,
            "within" to rule.punishment?.within?.toSeconds(),
            "now" to clock.instant().toTimestamp(),
        )
    }

    private enum class Kind(
        val read: (JsonNode) -> ChatCheck,
    ) {
        WORDS({ ChatCheck.Words(it.texts(JdbcChatRuleStore.WORDS)) }),
        LINKS({ ChatCheck.Links(it.texts(ALLOWED)) }),
        REPEATS({ ChatCheck.Repeats(Duration.ofSeconds(it[SECONDS].asLong())) }),
        CAPITALS({ ChatCheck.Capitals(it[PERCENT].asInt(), it[LETTERS].asInt()) }),
    }

    private companion object {
        const val WORDS = "words"
        const val ALLOWED = "allowed"
        const val SECONDS = "seconds"
        const val PERCENT = "percent"
        const val LETTERS = "letters"

        fun JsonNode.texts(field: String) = this[field].values().map { it.asString() }
    }
}
