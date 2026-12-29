package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.privacy.Mentions
import io.ogwars.cloud.domain.store.PseudonymStore
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository

/** Narrows the entries down for [Mentions], which knows whole words and which of an entry's texts to look at. */
internal const val HOLDS_A_TERM =
    "exists (select 1 from jsonb_each_text(metadata) held, unnest(array[:terms]::text[]) term " +
        "where position(lower(term) in lower(held.value)) > 0)"

/** Where moderators write in their own words, which may name anybody. */
private enum class Writing(
    val table: String,
    val column: String,
    /** Which rows hold words of their own. */
    val own: String = "true",
    val fileNames: Boolean = false,
) {
    // The others carry a template's name, which is nobody's.
    PUNISHMENTS("punishments", "reason", own = "step is null"),
    NOTES("player_notes", "text"),
    COMMENTS("case_comments", "text"),
    FILE_NAMES("case_files", "name", fileNames = true),
    CHAT("case_chat", "text"),
}

/**
 * Audit entries, job and template authors, and what moderators gave and wrote are the records that name people (D-0049).
 */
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
        val person = Mentions(identifier, names)
        val inFileNames = Mentions(identifier, names, Mentions.FILE_NAME_LETTERS)
        var changed =
            update(
                "update audit_log set actor_id = :pseudonym where actor_type in ($PERSONS) and actor_id = :id",
                identifier,
                pseudonym,
            ) +
                update("update audit_log set target_id = :pseudonym where target_id = :id", identifier, pseudonym) +
                replaceMentions(person, pseudonym) +
                Writing.entries.sumOf { replaceIn(it, if (it.fileNames) inFileNames else person, pseudonym) }
        actors.forEach { (actor, replacement) ->
            changed += update("update jobs set created_by = :pseudonym where created_by = :id", actor, replacement)
            changed +=
                update(
                    "update template_versions set created_by = :pseudonym where created_by = :id",
                    actor,
                    replacement,
                )
            changed +=
                moderator("punishments", "issued_by", actor, replacement) +
                moderator("punishments", "lifted_by", actor, replacement) +
                moderator("player_notes", "written_by", actor, replacement) +
                moderator("case_comments", "written_by", actor, replacement) +
                moderator("case_files", "added_by", actor, replacement) +
                freeCases(actor, identifier) +
                moderator("cases", "closed_by", actor, replacement)
        }
        return changed
    }

    /** Nobody works on a case any more once they are erased. */
    private fun freeCases(
        actor: String,
        identifier: String,
    ) = jdbc
        .sql(
            """
            update cases set taken_by = null, taken_by_name = null, taken_by_player = null, taken_at = null,
                holder_seen_at = null, version = version + 1
            where taken_by = :actor or taken_by_player::text = :id
            """.trimIndent(),
        ).param("actor", actor)
        .param("id", identifier)
        .update()

    /** Beside whom a [table] names in [column] stands what they were called. */
    private fun moderator(
        table: String,
        column: String,
        actor: String,
        replacement: String,
    ) = update(
        "update $table set $column = :pseudonym, ${column}_name = null where $column = :id",
        actor,
        replacement,
    )

    private fun replaceMentions(
        person: Mentions,
        pseudonym: String,
    ): Int =
        jdbc
            .sql("select id, metadata from audit_log where $HOLDS_A_TERM")
            .param("terms", person.terms)
            .query { rs, _ -> rs.uuid("id") to json.readStringMap(rs.getString("metadata")) }
            .list()
            .filter { (_, held) -> person.areIn(held) }
            .sumOf { (id, held) ->
                jdbc
                    .sql("update audit_log set metadata = cast(:metadata as jsonb) where id = :id")
                    .param("id", id)
                    .param("metadata", json.write(person.replaceIn(held, pseudonym)))
                    .update()
            }

    /** What moderators wrote themselves stays with other players, so it must not name this one. */
    private fun replaceIn(
        writing: Writing,
        person: Mentions,
        pseudonym: String,
    ): Int =
        jdbc
            .sql(
                """
                select id, ${writing.column} as written from ${writing.table}
                where ${writing.own} and exists (select 1 from unnest(array[:terms]::text[]) term
                    where position(lower(term) in lower(${writing.column})) > 0)
                """.trimIndent(),
            ).param("terms", person.terms)
            .query { rs, _ -> rs.uuid("id") to mapOf(REASON to rs.getString("written")) }
            .list()
            .filter { (_, held) -> person.areIn(held) }
            .sumOf { (id, held) ->
                jdbc
                    .sql("update ${writing.table} set ${writing.column} = :written where id = :id")
                    .param("id", id)
                    .param("written", person.replaceIn(held, pseudonym).getValue(REASON))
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

/** As audit entries call it, among what people write themselves. */
private const val REASON = "reason"

internal val PERSONS = Actor.PERSON_TYPES.joinToString { "'${it.name}'" }
