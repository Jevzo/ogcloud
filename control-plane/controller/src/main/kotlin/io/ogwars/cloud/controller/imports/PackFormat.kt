package io.ogwars.cloud.controller.imports

import io.ogwars.cloud.domain.runtime.RuntimeProfile
import java.net.URI

/** Where one file of the template comes from. */
sealed interface PackSource {
    data class Download(
        val url: URI,
        val sha1: String,
        val sha512: String,
    ) : PackSource

    /** An entry of the pack's own zip. */
    data class Entry(
        val name: String,
    ) : PackSource
}

/** A file in the pack's zip. */
data class PackEntry(
    val name: String,
    val sizeBytes: Long,
)

/** The pack's zip as a format reads it. */
interface PackContent {
    /** Its files, without directories. */
    val entries: List<PackEntry>

    /** A small file's bytes; null when the pack has no entry [name]. */
    fun read(name: String): ByteArray?
}

/** What becomes of a pack: every file of the template by its path, in order, and what the operator should know. */
data class PackPlan(
    val name: String,
    val files: Map<String, PackSource>,
    val warnings: List<String>,
)

/** A kind of modpack. It decides what a pack becomes before anything is downloaded or written. */
interface PackFormat {
    /** What an import job names it by. */
    val id: String

    fun plan(
        pack: PackContent,
        profile: RuntimeProfile,
    ): PackPlan
}
