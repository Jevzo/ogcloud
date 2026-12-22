package io.ogwars.cloud.controller.imports

import tools.jackson.databind.json.JsonMapper
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Modrinth packs as launchers write them, for the profile `fabric-26.3` unless a test says otherwise. */
object PackFixtures {
    const val CDN = "https://cdn.modrinth.com"
    val FABRIC = mapOf("minecraft" to "26.3", "fabric-loader" to "0.20.1")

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
