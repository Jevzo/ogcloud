package io.ogwars.cloud.controller.imports

import io.ogwars.cloud.domain.runtime.RuntimeProfile
import tools.jackson.databind.json.JsonMapper
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Modrinth packs as launchers write them, for the profile `fabric-26.3` unless a test says otherwise. */
object PackFixtures {
    const val CDN = "https://cdn.modrinth.com"

    /** What a pack made for the Fabric profile needs; the weekly bump moves its loader. */
    val FABRIC =
        requireNotNull(RuntimeProfile.find("fabric-26.3")).let {
            mapOf("minecraft" to it.version, "fabric-loader" to requireNotNull(it.loader))
        }

    fun file(
        path: String,
        content: String = path,
        url: String = "$CDN/data/AABBCCDD/versions/11223344/${path.substringAfterLast('/')}",
        server: String? = "required",
        change: Map<String, Any?> = emptyMap(),
    ): Map<String, Any?> =
        mapOf(
            "path" to path,
            "hashes" to mapOf("sha1" to hash("SHA-1", content), "sha512" to hash("SHA-512", content)),
            "env" to server?.let { mapOf("client" to "required", "server" to it) },
            "downloads" to listOf(url),
            "fileSize" to content.length,
        ) + change

    fun index(
        files: List<Map<String, Any?>> = emptyList(),
        dependencies: Map<String, String> = FABRIC,
        change: Map<String, Any?> = emptyMap(),
    ): ByteArray =
        JsonMapper.builder().build().writeValueAsBytes(
            mapOf(
                "formatVersion" to 1,
                "game" to "minecraft",
                "versionId" to "1.4.0",
                "name" to "Cobble Pack",
                "files" to files,
                "dependencies" to dependencies,
            ) + change,
        )

    /** The pack's zip; a null [index] leaves the index out. */
    fun pack(
        index: ByteArray? = index(),
        overrides: Map<String, String> = emptyMap(),
    ): ByteArray =
        ByteArrayOutputStream()
            .also { out ->
                ZipOutputStream(out).use { zip ->
                    index?.let {
                        zip.putNextEntry(ZipEntry(PackIndex.FILE_NAME))
                        zip.write(it)
                    }
                    overrides.forEach { (name, content) ->
                        zip.putNextEntry(ZipEntry(name))
                        zip.write(content.toByteArray())
                    }
                }
            }.toByteArray()

    fun hash(
        algorithm: String,
        content: String,
    ): String = hash(algorithm, content.toByteArray())

    fun hash(
        algorithm: String,
        content: ByteArray,
    ): String = HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(content))
}

/** A pack's zip as a map of its files, whose sizes do not matter. */
class MapContent(
    private val files: Map<String, ByteArray>,
) : PackContent {
    constructor(index: ByteArray, vararg entries: String) :
        this(mapOf(PackIndex.FILE_NAME to index) + entries.associateWith { byteArrayOf() })

    override val entries = files.keys.map { PackEntry(it, sizeBytes = 1) }

    override fun read(name: String): ByteArray? = files[name]
}
