package io.ogwars.cloud.text

/** Every ending a web address can have, as IANA lists them (data.iana.org/TLD), but for those in other alphabets. */
internal object TopLevelDomains {
    private val all: Set<String> =
        checkNotNull(TopLevelDomains::class.java.getResourceAsStream("top-level-domains.txt"))
            .bufferedReader()
            .useLines { lines -> lines.filterNot { it.startsWith('#') }.map(String::lowercase).toSet() }

    operator fun contains(ending: String): Boolean = ending in all
}
