package io.ogwars.cloud.domain.template

import java.util.UUID

/** Where an uploaded modpack waits in object storage for the job that imports it (D-0273). */
object PackKeys {
    /** Every staged pack starts with this. */
    const val PREFIX = "imports/"
    private const val PACK = ".mrpack"

    fun of(jobId: UUID): String = "$PREFIX$jobId$PACK"
}
