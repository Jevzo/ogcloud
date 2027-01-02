package io.ogwars.cloud.examples.lobby

import java.time.Duration

/** As in 12,500. */
internal fun Long.grouped(): String = "%,d".format(java.util.Locale.ENGLISH, this)

/** As in 3h 25m, or 25m below an hour. */
internal fun Duration.short(): String = if (toHours() > 0) "${toHours()}h ${toMinutesPart()}m" else "${toMinutes()}m"
