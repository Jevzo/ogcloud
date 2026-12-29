package io.ogwars.cloud.text

/** A word or phrase of a [ChatFilter.Words], with an optional `*` at its ends, and the ways players write it. */
internal class ListedWord(
    val word: String,
) {
    private val plain = Written(word).plain
    private val parts = plain.trim(ANYTHING).split(NO_LETTER).filter(String::isNotEmpty)

    init {
        require(word.length <= MAX_LENGTH) { "'$word' is longer than $MAX_LENGTH characters" }
        require(word == word.trim() && parts.isNotEmpty()) { "'$word' is no word" }
        require(plain.trim(ANYTHING).none { it == ANYTHING || it in SIGNS }) {
            "'$word' holds a sign: write the letter itself, and a * only at the start or the end"
        }
    }

    /** Whether it may stand at the start, or at the end, of a longer word. */
    val openStart: Boolean = plain.startsWith(ANYTHING)
    val openEnd: Boolean = plain.endsWith(ANYTHING)
    val isNumber: Boolean = parts.none { part -> part.any(Char::isLetter) }

    /** For each place the characters it takes: as it is listed, and with every letter set apart, as in `w o r d`. */
    val ways: List<List<String>>

    init {
        val written = parts.map { part -> part.map { "$it${LOOK_ALIKES[it].orEmpty()}" } }
        val asListed = written.reduce { phrase, next -> phrase + BETWEEN + next }
        val apart = written.first().flatMap { listOf(BETWEEN, it) }.drop(1)
        // Figures with something between them are another number: 1.8.8 holds no 88.
        val isWord = parts.size == 1 && apart.size > 1 && !isNumber
        ways = if (isWord) listOf(asListed, apart) else listOf(asListed)
        require(ways.all { it.size <= Long.SIZE_BITS }) { "'$word' is too long" }
    }

    companion object {
        /** Set apart it takes twice the places, and a [WordScanner] has 64 for each way. */
        const val MAX_LENGTH = 32

        /** No sign that may stand for a letter, but for the `*` at the ends. */
        const val PATTERN = "^\\*?[^*@!|$+]+\\*?$"

        /** The place between two words. */
        const val BETWEEN = ""
        private const val ANYTHING = '*'
        private val NO_LETTER = Regex("[^\\p{L}\\p{N}]+")

        private val LOOK_ALIKES =
            mapOf(
                'a' to "4@",
                'b' to "8",
                'e' to "3",
                'g' to "9",
                'i' to "1!|",
                'l' to "1|",
                'o' to "0",
                's' to "5$",
                't' to "7+",
                'z' to "2",
            )
        private val SIGNS = LOOK_ALIKES.values.joinToString("").filterNot(Char::isLetterOrDigit)
    }
}
