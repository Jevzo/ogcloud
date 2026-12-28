package io.ogwars.cloud.node.core.text

import io.ogwars.cloud.contracts.TypedDurations
import io.ogwars.cloud.text.RichText
import java.time.Duration

private class TimeUnitText(
    val length: Duration,
    val one: Message,
    val many: Message,
)

private val UNITS =
    listOf(
        TimeUnitText(TypedDurations.YEAR, Message.TIME_YEAR, Message.TIME_YEARS),
        TimeUnitText(TypedDurations.MONTH, Message.TIME_MONTH, Message.TIME_MONTHS),
        TimeUnitText(Duration.ofDays(1), Message.TIME_DAY, Message.TIME_DAYS),
        TimeUnitText(Duration.ofHours(1), Message.TIME_HOUR, Message.TIME_HOURS),
        TimeUnitText(Duration.ofMinutes(1), Message.TIME_MINUTE, Message.TIME_MINUTES),
        TimeUnitText(Duration.ofSeconds(1), Message.TIME_SECOND, Message.TIME_SECONDS),
    )

/**
 * A length of time in words, in its two largest units: "6 days 23 hours". It is rounded up, so that seven days are still
 * "7 days" a moment after they began.
 */
fun Messages.timeSpan(duration: Duration): RichText {
    val largest = UNITS.indexOfFirst { duration >= it.length }.takeIf { it >= 0 } ?: UNITS.lastIndex
    val smallest = UNITS[(largest + 1).coerceAtMost(UNITS.lastIndex)].length
    val rounded = smallest.multipliedBy(duration.plus(smallest).minusNanos(1).dividedBy(smallest))
    val first = if (largest > 0 && rounded >= UNITS[largest - 1].length) largest - 1 else largest
    var rest = rounded
    val parts =
        UNITS.drop(first).take(2).mapNotNull { unit ->
            val count = rest.dividedBy(unit.length)
            rest -= unit.length.multipliedBy(count)
            if (count == 0L) null else text(if (count == 1L) unit.one else unit.many, "count" to count)
        }
    return parts.reduceOrNull { spoken, part -> spoken + RichText.plain(" ") + part }
        ?: text(Message.TIME_SECONDS, "count" to 0)
}
