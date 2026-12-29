package io.ogwars.cloud.text

/**
 * Looks for many words at once, in a time that depends on the length of the text and of the list alone: players choose
 * the text, and a regular expression can be made to try for minutes. Every way to write a word is a row of places,
 * packed into longs; one pass moves along all rows at the same time.
 */
internal class WordScanner(
    words: Collection<String>,
) {
    private class Row(
        val word: String,
        val slot: Int,
        val end: Long,
    )

    private val rows = mutableListOf<Row>()
    private val slots: Int

    // Per slot: where rows begin and end, those that may do so within a word, and those that find numbers.
    private val starts: LongArray
    private val openStarts: LongArray
    private val ends: LongArray
    private val openEnds: LongArray
    private val numbers: LongArray

    /** The places that take what is between words, and those that take a character of their own. */
    private val between: LongArray
    private val places = HashMap<Char, LongArray>()

    /** Per character the slots in which a row can begin with it, at the start of a word and within one. */
    private val beginnings: Map<Char, IntArray>
    private val openBeginnings: Map<Char, IntArray>

    init {
        val ways = words.map(::ListedWord).flatMap { word -> word.ways.map { word to it } }
        // First fit, so that no row is split between two longs.
        val used = mutableListOf<Int>()
        val positions =
            ways.map { (_, way) ->
                val slot = used.indexOfFirst { it + way.size <= Long.SIZE_BITS }
                if (slot >= 0) {
                    (slot to used[slot]).also { used[slot] += way.size }
                } else {
                    used += way.size
                    used.lastIndex to 0
                }
            }
        slots = used.size
        starts = LongArray(slots)
        openStarts = LongArray(slots)
        ends = LongArray(slots)
        openEnds = LongArray(slots)
        numbers = LongArray(slots)
        between = LongArray(slots)
        ways.forEachIndexed { index, (word, way) -> add(word, way, positions[index].first, positions[index].second) }
        beginnings = places.mapValues { (_, own) -> own.slotsWithAnyOf(starts) }
        openBeginnings = places.mapValues { (_, own) -> own.slotsWithAnyOf(openStarts) }
    }

    private fun LongArray.slotsWithAnyOf(other: LongArray): IntArray =
        indices.filter { this[it] and other[it] != 0L }.toIntArray()

    private fun add(
        word: ListedWord,
        way: List<String>,
        slot: Int,
        first: Int,
    ) {
        val start = 1L shl first
        val end = 1L shl (first + way.lastIndex)
        starts[slot] = starts[slot] or start
        ends[slot] = ends[slot] or end
        if (word.openStart) openStarts[slot] = openStarts[slot] or start
        if (word.openEnd) openEnds[slot] = openEnds[slot] or end
        way.forEachIndexed { index, characters ->
            val place = 1L shl (first + index)
            if (word.isNumber) numbers[slot] = numbers[slot] or place
            if (characters == ListedWord.BETWEEN) between[slot] = between[slot] or place
            characters.forEach { character ->
                val own = places.getOrPut(character) { LongArray(slots) }
                own[slot] = own[slot] or place
            }
        }
        rows += Row(word.word, slot, end)
    }

    /** The first listed word that stands in [plain], as it was listed. */
    fun find(plain: String): String? = Pass(plain).find()

    /** One look at one text. Hardly a row is under way at any time, so only slots with one are moved on. */
    private inner class Pass(
        private val plain: String,
    ) {
        private val here = LongArray(slots)

        /** The same without what holds only figures and signs so far: 455 looks like a word but is a number. */
        private val lettered = LongArray(slots)

        /** The first [underWay] of these are the slots with a row under way. */
        private val active = IntArray(slots)
        private var underWay = 0

        fun find(): String? {
            for (index in plain.indices) {
                val found = Step(index).run()
                if (found != null) return found
            }
            return null
        }

        private inner class Step(
            index: Int,
        ) {
            private val character = plain[index]
            private val own = places[character]
            private val solid = character.isLetterOrDigit()
            private val begins = index == 0 || !plain[index - 1].isLetterOrDigit()
            private val stops = index == plain.lastIndex || !plain[index + 1].isLetterOrDigit()

            // What stands before or after the point of a longer number is no number of its own.
            private val afterPoint = begins && hasFigureAndPoint(index - 2, index - 1)
            private val beforePoint = stops && hasFigureAndPoint(index + 2, index + 1)

            fun run(): String? {
                val before = underWay
                underWay = 0
                for (at in 0 until before) move(active[at])?.let { return it }
                val beginning = (if (begins) beginnings else openBeginnings)[character] ?: return null
                for (slot in beginning) if (here[slot] == 0L) move(slot)?.let { return it }
                return null
            }

            private fun move(slot: Int): String? {
                val fits = (own?.get(slot) ?: 0L) or (if (solid) 0L else between[slot])
                val first =
                    when {
                        !begins -> openStarts[slot]
                        afterPoint -> starts[slot] and numbers[slot].inv()
                        else -> starts[slot]
                    }
                val next = (onward(here, slot) or first) and fits
                here[slot] = next
                lettered[slot] =
                    if (character.isLetter()) next else (onward(lettered, slot) and fits) or (next and numbers[slot])
                if (next != 0L) active[underWay++] = slot
                val last =
                    when {
                        !stops -> openEnds[slot]
                        beforePoint -> ends[slot] and numbers[slot].inv()
                        else -> ends[slot]
                    }
                val found = lettered[slot] and last
                return if (found == 0L) null else rows.first { it.slot == slot && it.end and found != 0L }.word
            }
        }

        private fun hasFigureAndPoint(
            figure: Int,
            point: Int,
        ): Boolean = plain.getOrNull(figure)?.isDigit() == true && (plain[point] == '.' || plain[point] == ',')
    }

    /** A place may be taken again and again, however long a letter is drawn out, and leads to the next one of its row. */
    private fun onward(
        state: LongArray,
        slot: Int,
    ): Long = state[slot] or (state[slot] shl 1 and starts[slot].inv())
}
