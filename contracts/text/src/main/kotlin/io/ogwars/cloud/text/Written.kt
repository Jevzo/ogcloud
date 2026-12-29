package io.ogwars.cloud.text

import java.text.Normalizer

/** What a player wrote, for any number of [ChatFilter]s: what all of them need is worked out once. */
class Written(
    internal val text: String,
) {
    /**
     * In small letters, without accents, styled letters, invisible characters and letters of other alphabets that look
     * alike.
     */
    internal val plain: String

    /** For each character of [plain] where it comes from in [text]. */
    private var origins = IntArray(text.length)

    init {
        val folded = StringBuilder(text.length)
        var index = 0
        while (index < text.length) {
            val point = text.codePointAt(index)
            val start = folded.length
            if (point < NOT_ASCII) folded.append(point.toChar().lowercaseChar()) else folded.append(fold(point))
            if (folded.length > origins.size) origins = origins.copyOf(folded.length * 2)
            origins.fill(index, start, folded.length)
            index += Character.charCount(point)
        }
        plain = folded.toString()
    }

    /** What stands in [text] where [plain] has [range]. */
    internal fun original(range: IntRange): String {
        val last = origins[range.last]
        return text.substring(origins[range.first], last + Character.charCount(text.codePointAt(last)))
    }

    internal companion object {
        private const val NOT_ASCII = 128

        /** One character of a player's may stand for a whole sentence, so whatever gets longer than this stays as it is. */
        const val LONGEST_FOLD = 4

        /** Korean syllables fall apart into letters, which would only make them longer. */
        private val SYLLABLES = 0xAC00..0xD7A3

        /** Letters in dark circles, in dark squares and as flags, each from A to Z. */
        private val FIRST_OF_STYLED = listOf(0x1F150, 0x1F170, 0x1F1E6)
        private const val LETTERS = 26

        private val UNSEEN =
            setOf(
                Character.NON_SPACING_MARK,
                Character.ENCLOSING_MARK,
                Character.COMBINING_SPACING_MARK,
                Character.FORMAT,
            )

        private val ALIKE: Map<Char, String> =
            buildMap {
                fun alike(
                    letters: String,
                    latin: String,
                ) = letters.zip(latin).forEach { (letter, same) -> put(letter, same.toString()) }
                // Cyrillic, then Greek, whose capitals look like other letters than the small ones do.
                alike("аеосрхуіѕһјԁвкмнт", "aeocpxyishjdbkmht")
                alike("οανρυικετχ", "oavpuiketx")
                alike("ΑΒΕΖΗΙΚΜΝΟΡΤΥΧ", "abezhikmnoptyx")
                alike("ᴀʙᴄᴅᴇꜰɢʜɪᴊᴋʟᴍɴᴏᴘʀꜱᴛᴜᴠᴡʏᴢ", "abcdefghijklmnoprstuvwyz")
                alike("đðøłħŧı。", "ddolhti.")
                put('ß', "ss")
                put('æ', "ae")
                put('œ', "oe")
            }

        private fun fold(point: Int): String {
            FIRST_OF_STYLED.forEach { if (point - it in 0 until LETTERS) return ('a' + (point - it)).toString() }
            val written = Character.toString(point)
            val apart = if (point in SYLLABLES) written else Normalizer.normalize(written, Normalizer.Form.NFKD)
            if (apart.length > LONGEST_FOLD) return written
            return buildString(apart.length) {
                apart.forEach { character ->
                    val small = character.lowercaseChar()
                    if (Character.getType(character).toByte() !in UNSEEN) {
                        append(ALIKE[character] ?: ALIKE[small] ?: small)
                    }
                }
            }
        }
    }
}
