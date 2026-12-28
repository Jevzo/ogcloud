package io.ogwars.cloud.contracts

import java.time.Duration

/**
 * How long a rank or a punishment lasts as admins type it, in the dashboard and in game: "1Y 2M 3w 4d 5h 6m 7s", also
 * without the spaces, or "-1" for one that never ends, which is null.
 */
object TypedDurations {
    const val PERMANENT = "-1"
    private const val MAX_YEARS = 100L
    private const val MINUTES_PER_YEAR = 525_960L

    /** Nothing that ends lasts longer, see [requireSensible]. */
    const val MAX_SECONDS = MAX_YEARS * MINUTES_PER_YEAR * 60

    /** Calendar averages, as in v1: a month is 30.4375 days and a year 365.25 days. */
    @JvmField
    val MONTH: Duration = Duration.ofMinutes(43_830)

    @JvmField
    val YEAR: Duration = Duration.ofMinutes(MINUTES_PER_YEAR)

    private val UNITS: List<Pair<Char, Duration>> =
        listOf(
            'Y' to YEAR,
            'M' to MONTH,
            'w' to Duration.ofDays(7),
            'd' to Duration.ofDays(1),
            'h' to Duration.ofHours(1),
            'm' to Duration.ofMinutes(1),
            's' to Duration.ofSeconds(1),
        )
    private val unitByChar = UNITS.toMap()
    private val MAX = Duration.ofSeconds(MAX_SECONDS)
    private const val TOO_LONG = "At most $MAX_YEARS years; use $PERMANENT for what never ends"

    /** Between two parts, which need no space. */
    private val BETWEEN = Regex("\\s+|(?<=[A-Za-z])(?=\\d)")

    /** Null for what never ends; throws [IllegalArgumentException] for malformed text and beyond [requireSensible]. */
    @JvmStatic
    fun parse(text: String): Duration? {
        val trimmed = text.trim()
        if (trimmed == PERMANENT) return null
        val parts = trimmed.split(BETWEEN).filter(String::isNotEmpty)
        require(parts.isNotEmpty()) { "The duration is empty" }
        return try {
            parts.fold(Duration.ZERO) { sum, part -> sum + part(part) }.also(::requireSensible)
        } catch (e: ArithmeticException) {
            throw IllegalArgumentException(TOO_LONG, e)
        }
    }

    /** Refuses more than a lifetime: whoever means for ever says so, and no date lies past the year 9999. */
    @JvmStatic
    fun requireSensible(duration: Duration) = require(duration <= MAX) { TOO_LONG }

    @JvmStatic
    fun format(duration: Duration?): String {
        if (duration == null) return PERMANENT
        var remaining = duration
        return UNITS
            .mapNotNull { (char, unit) ->
                val count = remaining.dividedBy(unit)
                remaining -= unit.multipliedBy(count)
                if (count > 0) "$count$char" else null
            }.joinToString(" ")
    }

    private fun part(text: String): Duration {
        val unit = unitByChar[text.last()] ?: throw IllegalArgumentException("Unknown time unit in '$text'")
        val amount = text.dropLast(1).toLongOrNull()
        require(amount != null && amount > 0) { "Invalid amount in '$text'" }
        return unit.multipliedBy(amount)
    }
}
