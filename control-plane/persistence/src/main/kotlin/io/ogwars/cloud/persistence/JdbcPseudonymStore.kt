package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.privacy.Mentions
import io.ogwars.cloud.domain.privacy.Person
import io.ogwars.cloud.domain.store.Mention
import io.ogwars.cloud.domain.store.MentionPlace
import io.ogwars.cloud.domain.store.PseudonymStore
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository

/** Narrows the entries down for [Mentions], which knows whole words and which of an entry's texts to look at. */
internal const val HOLDS_A_TERM =
    "exists (select 1 from jsonb_each_text(metadata) held, unnest(array[:terms]::text[]) term " +
        "where position(lower(term) in lower(held.value)) > 0)"

/** Where people write in their own words, which may name anybody. */
private enum class Writing(
    val place: MentionPlace,
    val table: String,
    val column: String,
    val writtenAt: String,
    /** Which rows hold words of their own. */
    val own: String = "true",
    /** Which of those anybody may read whom they name. */
    val shown: String = "true",
    val byPlayers: Boolean = false,
) {
    // The others carry a template's name, which is nobody's.
    PUNISHMENTS(MentionPlace.PUNISHMENT, "punishments", "reason", "issued_at", own = "step is null"),
    NOTES(MentionPlace.NOTE, "player_notes", "text", "written_at"),
    COMMENTS(MentionPlace.CASE_COMMENT, "case_comments", "text", "written_at"),
    FILE_NAMES(MentionPlace.CASE_FILE, "case_files", "name", "added_at"),
    CHAT(MentionPlace.CASE_CHAT, "case_chat", "text", "said_at", shown = "not private", byPlayers = true),

    // May have been a private message.
    HELD_BACK(
        MentionPlace.HELD_BACK,
        "case_reports",
        "held_back",
        "reported_at",
        shown = "false",
        byPlayers = true,
    ),

    // The others carry a reason the owner configured. A plugin knows players alone.
    PLUGIN_REPORTS(
        MentionPlace.PLUGIN_REPORT,
        "case_reports",
        "reason",
        "reported_at",
        own = "plugin_group is not null",
        byPlayers = true,
    ),
    ;

    fun mentionsOf(person: Person) =
        if (this == FILE_NAMES) Mentions(person, Mentions.FILE_NAME_LETTERS) else Mentions(person)

    companion object {
        fun about(person: Person) = entries.filter { person.plays || !it.byPlayers }
    }
}

/**
 * Audit entries, job and template authors, and what moderators gave and wrote are the records that name people (D-0049).
 */
@Repository
class JdbcPseudonymStore(
    private val jdbc: JdbcClient,
    private val json: JsonCodec,
) : PseudonymStore {
    override fun mentions(person: Person): List<Mention> =
        Writing.about(person).flatMap { mentionsIn(it, person, it.shown) }.sortedBy(Mention::writtenAt)

    override fun pseudonymise(
        person: Person,
        pseudonym: String,
    ): Int {
        val identifier = person.identifier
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
                replaceMentions(person, pseudonym) +
                Writing.about(person).sumOf { replaceIn(it, person, pseudonym) }
        actors.forEach { (actor, replacement) ->
            changed += update("update jobs set created_by = :pseudonym where created_by = :id", actor, replacement)
            changed +=
                update(
                    "update template_versions set created_by = :pseudonym where created_by = :id",
                    actor,
                    replacement,
                )
            changed += freeCases(actor, identifier) + SIGNATURES.sumOf { sign(it, actor, replacement) }
        }
        return changed
    }

    override fun forgetName(actor: Actor) {
        freeCases(actor.toString(), actor.id)
        SIGNATURES.forEach { sign(it, actor.toString(), actor.toString()) }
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

    /** What they were called goes in any case. */
    private fun sign(
        signature: Pair<String, String>,
        actor: String,
        replacement: String,
    ): Int {
        val (table, column) = signature
        return update(
            "update $table set $column = :pseudonym, ${column}_name = null where $column = :id",
            actor,
            replacement,
        )
    }

    private fun replaceMentions(
        person: Person,
        pseudonym: String,
    ): Int {
        val mentions = Mentions(person)
        return jdbc
            .sql("select id, occurred_at, metadata from audit_log where $HOLDS_A_TERM")
            .param("terms", mentions.terms)
            .query { rs, _ ->
                Triple(rs.uuid("id"), rs.instant("occurred_at"), json.readStringMap(rs.getString("metadata")))
            }.list()
            .filter { (_, at, held) -> mentions.areIn(held, at) }
            .sumOf { (id, at, held) ->
                jdbc
                    .sql("update audit_log set metadata = cast(:metadata as jsonb) where id = :id")
                    .param("id", id)
                    .param("metadata", json.write(mentions.replaceIn(held, at, pseudonym)))
                    .update()
            }
    }

    /** What moderators wrote themselves stays with other players, so it must not name this one. */
    private fun replaceIn(
        writing: Writing,
        person: Person,
        pseudonym: String,
    ): Int {
        val mentions = writing.mentionsOf(person)
        return mentionsIn(writing, person).sumOf { (id, _, text, at) ->
            jdbc
                .sql("update ${writing.table} set ${writing.column} = :written where id = :id")
                .param("id", id)
                .param("written", mentions.replaceIn(mapOf(REASON to text), at, pseudonym).getValue(REASON))
                .update()
        }
    }

    private fun mentionsIn(
        writing: Writing,
        person: Person,
        which: String = "true",
    ): List<Mention> {
        val mentions = writing.mentionsOf(person)
        return jdbc
            .sql(
                """
                select distinct id, ${writing.column} as written, ${writing.writtenAt} as written_at from ${writing.table}
                where ${writing.own} and $which and exists (select 1 from unnest(array[:terms]::text[]) term
                    where position(lower(term) in lower(${writing.column})) > 0)
                """.trimIndent(),
            ).param("terms", mentions.terms)
            .query { rs, _ ->
                Mention(rs.uuid("id"), writing.place, rs.getString("written"), rs.instant("written_at"))
            }.list()
            .filter { mentions.areIn(mapOf(REASON to it.text), it.writtenAt) }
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

/** The tables and columns that say which moderator it was, beside each what they were called. */
private val SIGNATURES =
    listOf(
        "punishments" to "issued_by",
        "punishments" to "lifted_by",
        "player_notes" to "written_by",
        "case_comments" to "written_by",
        "case_files" to "added_by",
        "cases" to "closed_by",
    )

/** As audit entries call it, among what people write themselves. */
private const val REASON = "reason"

internal val PERSONS = Actor.PERSON_TYPES.joinToString { "'${it.name}'" }
