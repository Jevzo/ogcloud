package io.ogwars.cloud.controller.imports

import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI

/** The pack cannot be imported, and trying again would not change that; the message is for the operator. */
class PackRefusedException(
    message: String,
) : RuntimeException(message)

/** A file the pack does not contain but names, with the places it can be downloaded from. */
data class PackFile(
    val path: String,
    val sha1: String,
    val sha512: String,
    val downloads: List<URI>,
    val sizeBytes: Long,
    /** False for files the pack marks as unsupported on servers. */
    val onServers: Boolean,
)

/** A Modrinth pack's `modrinth.index.json`, format 1. */
data class PackIndex(
    val name: String,
    val version: String,
    val files: List<PackFile>,
    /** Versions by id: `minecraft`, and the loader as `fabric-loader`, `neoforge`, `forge` or `quilt-loader`. */
    val dependencies: Map<String, String>,
) {
    companion object {
        const val FILE_NAME = "modrinth.index.json"
        private const val FORMAT = 1
        private const val MAX_TEXT = 100
        private val SHA_1 = Regex("[0-9a-f]{40}")
        private val SHA_512 = Regex("[0-9a-f]{128}")
        private val mapper = JsonMapper.builder().build()

        fun parse(json: ByteArray): PackIndex {
            val root =
                try {
                    mapper.readTree(json)
                } catch (e: JacksonException) {
                    throw PackRefusedException("$FILE_NAME is not valid JSON: ${e.originalMessage}")
                }
            val format = root.path("formatVersion").asInt(0)
            if (format != FORMAT) throw PackRefusedException("The pack's format is $format; only $FORMAT is known")
            val game = root.path("game").asString("")
            if (game != "minecraft") throw PackRefusedException("The pack is for the game '${printable(game)}'")
            return PackIndex(
                name = printable(root.path("name").asString("")).ifBlank { "The pack" },
                version = printable(root.path("versionId").asString("")),
                files = root.path("files").values().map(::file),
                dependencies =
                    root.path("dependencies").properties().associate { (id, version) -> id to version.asString("") },
            )
        }

        private fun file(node: JsonNode): PackFile {
            val path = node.path("path").asString("")
            if (path.isEmpty()) throw PackRefusedException("$FILE_NAME lists a file without a path")
            return PackFile(
                path = path,
                sha1 = hash(node, "sha1", SHA_1, path),
                sha512 = hash(node, "sha512", SHA_512, path),
                downloads = node.path("downloads").values().mapNotNull { uri(it.asString("")) },
                sizeBytes = node.path("fileSize").asLong(0),
                onServers = node.path("env").path("server").asString("") != "unsupported",
            )
        }

        private fun hash(
            node: JsonNode,
            algorithm: String,
            pattern: Regex,
            path: String,
        ): String {
            val value =
                node
                    .path("hashes")
                    .path(algorithm)
                    .asString("")
                    .lowercase()
            if (!pattern.matches(value)) throw PackRefusedException("${printable(path)} has no valid $algorithm hash")
            return value
        }

        private fun uri(text: String): URI? =
            try {
                URI(text)
            } catch (_: java.net.URISyntaxException) {
                // Counts as no download; a file left with none is refused with its path.
                null
            }

        /** Packs are written by strangers, and their words end up in a job's message. */
        fun printable(text: String): String = text.filterNot(Char::isISOControl).take(MAX_TEXT)
    }
}
