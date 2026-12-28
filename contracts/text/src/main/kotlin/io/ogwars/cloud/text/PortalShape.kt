package io.ogwars.cloud.text

/**
 * The blocks a portal fills in its plane, as its record keeps them (D-0361): rows of `#` for a block of portal and `.`
 * for none. An upright portal's first row is its top one, a flat portal's the northernmost.
 */
data class PortalShape(
    val rows: List<String>,
) {
    /** Refuses what is no shape, before it is saved; a stored one is taken as it is. */
    fun requireValid() {
        require(rows.size in 1..MAX_SIDE) { "A portal has 1 to $MAX_SIDE rows, not ${rows.size}" }
        val width = rows.first().length
        require(width in 1..MAX_SIDE) { "A portal is 1 to $MAX_SIDE blocks wide, not $width" }
        require(rows.all { it.length == width }) { "Every row of a portal has the same length" }
        require(rows.all { row -> row.all { it == BLOCK || it == NONE } }) {
            "A portal's rows hold only '$BLOCK' and '$NONE'"
        }
        require(rows.any { BLOCK in it }) { "A portal has at least one block" }
    }

    companion object {
        const val MAX_SIDE = 64
        const val BLOCK = '#'
        const val NONE = '.'
    }
}
