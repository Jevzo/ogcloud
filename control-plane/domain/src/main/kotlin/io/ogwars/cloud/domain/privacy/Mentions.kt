package io.ogwars.cloud.domain.privacy

import io.ogwars.cloud.domain.audit.AuditEntry

/**
 * Finds a person in what an audit entry holds, as whole words and whatever their case: their id anywhere, a name they
 * go by only in what people wrote, or erasing a user called `admin` would rewrite who got the role of that name.
 */
class Mentions(
    identifier: String,
    names: Set<String>,
) {
    /** What to look for; blank names say nothing. */
    val terms: Set<String> = (names.filter(String::isNotBlank) + identifier).toSet()

    private val anywhere = wordsOf(setOf(identifier))
    private val inFreeText = wordsOf(terms)

    fun areIn(held: Map<String, String>): Boolean = held.any { (key, text) -> wordsFor(key).containsMatchIn(text) }

    fun replaceIn(
        held: Map<String, String>,
        pseudonym: String,
    ): Map<String, String> {
        val replacement = Regex.escapeReplacement(pseudonym)
        return held.mapValues { (key, text) -> wordsFor(key).replace(text, replacement) }
    }

    private fun wordsFor(key: String) = if (AuditEntry.isFreeText(key)) inFreeText else anywhere

    private fun wordsOf(terms: Set<String>) =
        Regex(terms.joinToString("|", "(?<!\\w)(?:", ")(?!\\w)") { Regex.escape(it) }, RegexOption.IGNORE_CASE)
}
