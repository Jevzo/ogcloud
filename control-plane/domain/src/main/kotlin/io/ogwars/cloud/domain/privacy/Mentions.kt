package io.ogwars.cloud.domain.privacy

/**
 * Finds a person in free text, such as an audited console command: their id or a name they go by, as a whole word and
 * whatever its case.
 */
class Mentions(
    identifier: String,
    names: Set<String>,
) {
    /** What to look for; blank names say nothing. */
    val terms: Set<String> = (names.filter(String::isNotBlank) + identifier).toSet()

    private val pattern =
        Regex(terms.joinToString("|", "(?<!\\w)(?:", ")(?!\\w)") { Regex.escape(it) }, RegexOption.IGNORE_CASE)

    fun isIn(text: String): Boolean = pattern.containsMatchIn(text)

    fun replaceIn(
        text: String,
        pseudonym: String,
    ): String = pattern.replace(text, Regex.escapeReplacement(pseudonym))
}
