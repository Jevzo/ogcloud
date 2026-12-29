package io.ogwars.cloud.text

import java.text.Normalizer

/** What one of the owner's rules looks for in what players write (D-0366). Servers and the API judge alike with it. */
sealed interface ChatFilter {
    /** What the rule holds [text] back for; null lets it pass. */
    fun find(text: Written): Found?

    fun find(text: String): Found? = find(Written(text))

    /** [part] is the listed word, or the address as it was written; null when it is the message as a whole. */
    data class Found(
        val part: String? = null,
    )

    /**
     * Whole words, also where letters are drawn out, replaced by look-alikes or set apart. A `*` at the start or the
     * end of a word takes whatever stands there as well. Throws for a word nobody could write.
     */
    class Words(
        words: Collection<String>,
    ) : ChatFilter {
        private val scanner = WordScanner(words)

        override fun find(text: Written): Found? = scanner.find(text.plain)?.let(::Found)

        companion object {
            const val MAX_LENGTH = ListedWord.MAX_LENGTH

            /** What a word may hold, also published in the API contract. */
            const val PATTERN = ListedWord.PATTERN
        }
    }

    /** Web and server addresses, but for those of [allowed] and what is below them. */
    class Links(
        allowed: Collection<String>,
    ) : ChatFilter {
        private val allowed = allowed.map(::composed)

        override fun find(text: Written): Found? =
            (IP_ADDRESS.findAll(text.plain).map { it.range } + hosts(text.plain))
                .map { HIDDEN_DOT.replace(composed(text.original(it)), ".") }
                // Letters that only look like those of an allowed address make another one.
                .find { host -> allowed.none { host == it || host.endsWith(".$it") } }
                ?.let(::Found)

        private fun hosts(plain: String): Sequence<IntRange> =
            HOST.findAll(plain).filter(::isAddress).mapNotNull { it.groups[HOST_NAME]?.range }

        /** A space that is missing after a full stop makes no address. */
        private fun isAddress(match: MatchResult): Boolean {
            val (scheme, name, ending, rest) = match.destructured
            val labels = DOT.split(name).dropLast(1)
            return when {
                scheme.isNotEmpty() || labels.first() == "www" -> true
                rest.isNotEmpty() -> ending in TopLevelDomains
                ending == GOOD_GAME && labels.size == 1 -> labels.last().length > SHORT_WORD
                ending in ENDINGS -> true
                else -> labels.size > 1 && labels.last().length > SHORT_WORD && ending in TopLevelDomains
            }
        }
    }

    /** Messages of at least [letters] letters of which [percent] or more are capitals. */
    class Capitals(
        private val percent: Int,
        private val letters: Int,
    ) : ChatFilter {
        override fun find(text: Written): Found? {
            val written = text.text.filter { it.isUpperCase() || it.isLowerCase() }
            val capitals = written.count(Char::isUpperCase)
            return if (written.length >= letters && capitals * ALL >= written.length * percent) Found() else null
        }
    }

    companion object {
        /** As much as a page of a book holds, the longest text a player writes at once. */
        const val MAX_TEXT = 1_024

        /** Shorter ones may be said again and again, as a `gg` after every round. */
        private const val SHORTEST_REPEATED = 4

        /** What two messages have in common that say the same; null for one too short to matter. */
        fun gist(text: Written): String? =
            SAID
                .findAll(text.plain)
                .joinToString("") { said ->
                    // Another number says something else, so each stands as it is.
                    if (said.value.last().isDigit()) " ${said.value} " else said.value.replace(DRAWN_OUT, "$1")
                }.takeIf { gist -> gist.count(Char::isLetterOrDigit) >= SHORTEST_REPEATED }

        private val SAID = Regex("(?:(?<![\\p{L}\\d])-)?\\d+(?:[.,:]\\d+){0,8}|\\p{L}+")
        private val DRAWN_OUT = Regex("(.)\\1+")
    }
}

private const val ALL = 100
private const val HOST_NAME = 2

// Players choose the text, so nothing here repeats without a limit where it could begin again at every character.
private const val DOT_IN_BRACKETS = "\\s{0,3}[(\\[{]\\s{0,3}(?:dot|punkt|\\.)\\s{0,3}[)\\]}]\\s{0,3}"
private const val ANY_DOT = "(?:\\.|$DOT_IN_BRACKETS)"
private val DOT = Regex(ANY_DOT)
private val HIDDEN_DOT = Regex(DOT_IN_BRACKETS)
private const val NUMBER = "(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)"
private val IP_ADDRESS = Regex("(?<![\\p{L}\\d.])$NUMBER(?:$ANY_DOT$NUMBER){3}(?!\\.?\\d)")
private const val LABEL = "[\\p{L}\\p{N}](?:[\\p{L}\\p{N}-]{0,61}[\\p{L}\\p{N}])?"
private val HOST =
    Regex(
        "(?<![\\p{L}\\p{N}.-])(https?://)?((?:$LABEL$ANY_DOT){1,8}(\\p{L}{2,24}))(?![\\p{L}\\p{N}-])((?::\\d{1,5})?(?:/\\S*)?)",
    )

private fun composed(address: String) = Normalizer.normalize(address, Normalizer.Form.NFC).lowercase()

/** Up to here a word is more often one of a sentence, or of `ez.gg`, than the name of an address. */
private const val SHORT_WORD = 2
private const val GOOD_GAME = "gg"

/** What people recognise as an address without anything else. The other endings need a name before them, as `play` here. */
private val ENDINGS =
    setOf(
        "com",
        "net",
        "org",
        "info",
        "biz",
        "eu",
        "de",
        "ch",
        "li",
        "fr",
        "nl",
        "lu",
        "uk",
        "ie",
        "pt",
        "pl",
        "cz",
        "sk",
        "hu",
        "ro",
        "ru",
        "ua",
        "dk",
        "fi",
        "gr",
        "tr",
        "br",
        "ca",
        "au",
        "nz",
        "jp",
        "cn",
        "kr",
        "io",
        "gg",
        "gl",
        "tv",
        "cc",
        "ws",
        "xyz",
        "co",
        "ly",
        "tk",
        "ml",
        "ga",
        "cf",
        "gq",
        "website",
        "dev",
        "icu",
    )
