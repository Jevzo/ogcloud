package io.ogwars.cloud.text

/** Which block a portal is made of and how it lies: a nether portal stands along x or along z, an end portal is flat. */
enum class PortalKind {
    NETHER_X,
    NETHER_Z,
    END,
}

/** A portal's name, one per group; admins type it in game, so it is a single word. */
object PortalName {
    /** Also published in the API contract for the dashboard's form. */
    const val PATTERN = "^[A-Za-z0-9_-]{1,32}$"
    private val NAME = Regex(PATTERN)

    fun matches(name: String): Boolean = NAME.matches(name)
}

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
