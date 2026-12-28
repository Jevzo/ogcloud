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

/** Audit entries, job and template authors and whoever punished somebody are the records that name people (D-0049). */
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
        var changed =
            update(
                "update audit_log set actor_id = :pseudonym where actor_type in ($PERSONS) and actor_id = :id",
                identifier,
                pseudonym,
            ) +
                update("update audit_log set target_id = :pseudonym where target_id = :id", identifier, pseudonym) +
                replaceMentions(Mentions(identifier, names), pseudonym)
        actors.forEach { (actor, replacement) ->
            changed += update("update jobs set created_by = :pseudonym where created_by = :id", actor, replacement)
            changed +=
                update(
                    "update template_versions set created_by = :pseudonym where created_by = :id",
                    actor,
                    replacement,
                )
            changed += punisher("issued_by", actor, replacement) + punisher("lifted_by", actor, replacement)
        }
        return changed
    }

    /** Beside whom a punishment names in [column] stands what they were called. */
    private fun punisher(
        column: String,
        actor: String,
        replacement: String,
    ) = update(
        "update punishments set $column = :pseudonym, ${column}_name = null where $column = :id",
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

internal val PERSONS = Actor.PERSON_TYPES.joinToString { "'${it.name}'" }
