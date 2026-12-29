package io.ogwars.cloud.domain.moderation

/** What moderators write for each other in their own words: notes about players and comments on cases (D-0363). */
object TeamText {
    const val MAX_LENGTH = 2_000
    private const val LAYOUT = "\n\t"

    /** As it is stored: its lines end alike, whatever wrote them. */
    fun of(typed: String): String = typed.replace("\r\n", "\n").trim()

    /** Refuses a text nobody could read, before it is stored. */
    fun requireValid(text: String) {
        require(text.isNotBlank()) { "The text is empty" }
        require(text.length <= MAX_LENGTH) { "The text is longer than $MAX_LENGTH characters" }
        require(text.none { it.isISOControl() && it !in LAYOUT }) { "The text holds a control character" }
    }
}
