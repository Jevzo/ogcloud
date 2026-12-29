package io.ogwars.cloud.domain.privacy

import io.ogwars.cloud.domain.audit.AuditEntry
import java.time.Instant

/**
 * Finds a [person] in what an audit entry holds, as whole words and whatever their case: their id anywhere, a name they
 * go by only in what people wrote, or erasing a user called `admin` would rewrite who got the role of that name.
 */
class Mentions(
    private val person: Person,
    /** What a word consists of, so that parts of other names are nobody. */
    private val letters: String = "\\w",
) {
    /** What to look for; blank names say nothing. */
    val terms: Set<String> = termsOf(person.names)

    private val patterns = mutableMapOf<Set<String>, Regex>()

    fun areIn(
        held: Map<String, String>,
        writtenAt: Instant,
    ): Boolean = held.any { (key, text) -> wordsFor(key, writtenAt).containsMatchIn(text) }

    fun replaceIn(
        held: Map<String, String>,
        writtenAt: Instant,
        pseudonym: String,
    ): Map<String, String> {
        val replacement = Regex.escapeReplacement(pseudonym)
        return held.mapValues { (key, text) -> wordsFor(key, writtenAt).replace(text, replacement) }
    }

    private fun wordsFor(
        key: String,
        writtenAt: Instant,
    ): Regex {
        val terms = if (AuditEntry.isFreeText(key)) termsAt(writtenAt) else setOf(person.identifier)
        return patterns.getOrPut(terms) {
            Regex(
                terms.joinToString("|", "(?<!$letters)(?:", ")(?!$letters)") { Regex.escape(it) },
                RegexOption.IGNORE_CASE,
            )
        }
    }

    /** What could mean them in something written at [writtenAt]. */
    private fun termsAt(writtenAt: Instant) = termsOf(person.names.filter { it.wasTheirs(writtenAt) })

    private fun termsOf(names: List<UsedName>): Set<String> =
        (names.map(UsedName::name).filter(String::isNotBlank) + person.identifier).toSet()

    companion object {
        /** Files are called `Steve_fly.mp4`, so there an underscore ends a word, though names hold some. */
        const val FILE_NAME_LETTERS = "[\\p{L}\\p{N}]"
    }
}
