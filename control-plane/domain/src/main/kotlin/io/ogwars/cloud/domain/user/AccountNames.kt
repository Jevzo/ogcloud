package io.ogwars.cloud.domain.user

/**
 * What people type to name accounts, roles, machine clients and passkeys: trimmed, bounded and without control
 * characters. Checked when written, so a name from before a rule never keeps its owner from signing in.
 */
object AccountNames {
    const val MIN_USERNAME = 3
    const val MAX_USERNAME = 32

    /** The longest address mail servers take. */
    const val MAX_EMAIL = 254
    const val MAX_NAME = 64

    private val EMAIL = Regex("[^\\s@]+@[^\\s@]+")

    fun username(raw: String): String = bounded("A username", raw, MIN_USERNAME, MAX_USERNAME)

    fun email(raw: String): String =
        bounded("An email address", raw, 1, MAX_EMAIL).also {
            require(EMAIL.matches(it)) { "Invalid email address" }
        }

    /** The name of what [what] calls it, e.g. "A role". */
    fun name(
        what: String,
        raw: String,
    ): String = bounded("$what's name", raw, 1, MAX_NAME)

    private fun bounded(
        what: String,
        raw: String,
        min: Int,
        max: Int,
    ): String =
        raw.trim().also {
            require(it.length in min..max) { "$what has $min to $max characters" }
            require(it.none(Char::isISOControl)) { "$what has no control characters" }
        }
}
