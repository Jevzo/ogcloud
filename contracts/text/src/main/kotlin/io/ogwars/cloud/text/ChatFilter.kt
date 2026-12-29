package io.ogwars.cloud.text

import java.text.Normalizer

/** What one of the owner's rules looks for in what players write (D-0366). Servers and the API judge alike with it. */
sealed interface ChatFilter {
    /** What the rule holds [text] back for; null lets it pass. */
    fun find(text: String): Found?

    /** [part] is the listed word or the address; null when it is the message as a whole. */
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

        override fun find(text: String): Found? = scanner.find(plain(text))?.let(::Found)

        companion object {
            const val MAX_LENGTH = ListedWord.MAX_LENGTH
        }
    }

    /** Web and server addresses, but for those of [allowed] and what is below them. */
    class Links(
        allowed: Collection<String>,
    ) : ChatFilter {
        private val allowed = allowed.map(String::lowercase)

        override fun find(text: String): Found? {
            val written = HIDDEN_DOT.replace(plain(text), ".")
            val hosts =
                IP_ADDRESS.findAll(written).map { it.value } +
                    HOST.findAll(written).filter(::isAddress).map { it.groupValues[HOST_NAME] }
            return hosts.find { host -> allowed.none { host == it || host.endsWith(".$it") } }?.let(::Found)
        }

        /** A space that is missing after a full stop makes no address. */
        private fun isAddress(match: MatchResult): Boolean {
            val (scheme, name, ending, rest) = match.destructured
            val clear = scheme.isNotEmpty() || rest.isNotEmpty() || name.startsWith("www.")
            return clear || ending in ENDINGS || (ending in ENDINGS_THAT_ARE_WORDS && name.count { it == '.' } > 1)
        }
    }

    /** Messages of at least [letters] letters of which [percent] or more are capitals. */
    class Capitals(
        private val percent: Int,
        private val letters: Int,
    ) : ChatFilter {
        override fun find(text: String): Found? {
            val written = text.filter { it.isUpperCase() || it.isLowerCase() }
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
        fun gist(text: String): String? =
            plain(text)
                .filter(Char::isLetterOrDigit)
                .replace(DRAWN_OUT, "$1")
                .takeIf { it.length >= SHORTEST_REPEATED }

        /** In small letters, without accents, styled letters, invisible characters and letters of other alphabets that look alike. */
        internal fun plain(text: String): String =
            Normalizer
                .normalize(text, Normalizer.Form.NFKD)
                .replace(UNSEEN, "")
                .lowercase()
                .map { TWINS[it] ?: it }
                .joinToString("")

        private val UNSEEN = Regex("[\\p{M}\\p{Cf}]")
        private val DRAWN_OUT = Regex("(.)\\1+")

        /** Cyrillic and Greek letters nobody can tell from Latin ones. */
        private val TWINS = "аеосрхуіѕһјԁοανρυικ".zip("aeocpxyishjdoavpuik").toMap()
    }
}

private const val ALL = 100
private const val HOST_NAME = 2

// Players choose the text, so nothing here repeats without a limit where it could begin again at every character.
private val HIDDEN_DOT = Regex("\\s{0,3}[(\\[{]\\s{0,3}(?:dot|punkt|\\.)\\s{0,3}[)\\]}]\\s{0,3}")
private const val NUMBER = "(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)"
private val IP_ADDRESS = Regex("(?<![\\d.])$NUMBER(?:\\.$NUMBER){3}(?!\\.?\\d)")
private const val LABEL = "[\\p{L}\\p{N}](?:[\\p{L}\\p{N}-]{0,61}[\\p{L}\\p{N}])?"
private val HOST =
    Regex(
        "(?<![\\p{L}\\p{N}.-])(https?://)?((?:$LABEL\\.){1,8}(\\p{L}{2,24}))(?![\\p{L}\\p{N}-])((?::\\d{1,5})?(?:/\\S*)?)",
    )

/** What people recognise as an address without anything else. */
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
        "minecraft",
        "icu",
    )

/** Only with something before it, as in `play.example.fun`: a word of the next sentence is there more often. */
private val ENDINGS_THAT_ARE_WORDS =
    setOf(
        "at",
        "be",
        "es",
        "it",
        "se",
        "me",
        "club",
        "online",
        "site",
        "store",
        "shop",
        "fun",
        "pro",
        "app",
        "link",
        "network",
        "cloud",
        "host",
        "hosting",
        "space",
        "top",
        "vip",
        "games",
        "gaming",
        "server",
        "ink",
        "rip",
    )
