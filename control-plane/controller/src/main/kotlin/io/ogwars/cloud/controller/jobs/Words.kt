package io.ogwars.cloud.controller.jobs

import java.time.Duration

/** The duration as a job's message says it: "2 hours", "13 minutes", "1 minute 30 seconds". */
internal fun Duration.inWords(): String =
    listOf(
        counted(toHours(), "hour"),
        counted(toMinutesPart().toLong(), "minute"),
        counted(toSecondsPart().toLong(), "second"),
    ).filterNot { it.startsWith("0 ") }.joinToString(" ").ifEmpty { "0 seconds" }

/** "1 server", "3 servers". */
internal fun counted(
    count: Long,
    noun: String,
): String = if (count == 1L) "1 $noun" else "$count ${noun}s"

internal fun counted(
    count: Int,
    noun: String,
): String = counted(count.toLong(), noun)
