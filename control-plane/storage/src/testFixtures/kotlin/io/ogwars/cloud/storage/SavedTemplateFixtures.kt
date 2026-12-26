package io.ogwars.cloud.storage

import io.ogwars.cloud.contracts.internal.v1.TemplateFile
import io.ogwars.cloud.contracts.internal.v1.TemplateManifest
import io.ogwars.cloud.contracts.internal.v1.TemplatePart
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.store.ObjectStore
import io.ogwars.cloud.domain.template.TemplateKeys
import com.google.protobuf.ByteString
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.GZIPOutputStream

/** What a test saved in parts, as a game server's agent does (D-0323). */
class SavedInParts(
    val objectKey: String,
    val sha256: String,
    /** The list's own size, which a registration names. */
    val listBytes: Long,
    val parts: List<String>,
)

/** Saves [files] in parts of [partBytes], which are far smaller than an agent's. */
fun ObjectStore.saveInParts(
    groupId: GroupId,
    files: Map<String, String>,
    emptyDirectories: List<String> = emptyList(),
    background: Boolean = false,
    partBytes: Int = 8,
    id: UUID = UUID.randomUUID(),
): SavedInParts {
    val contents = files.mapValues { it.value.toByteArray() }
    val pieces =
        contents.values
            .fold(ByteArray(0), ByteArray::plus)
            .toList()
            .chunked(partBytes) { it.toByteArray() }
    val keys = pieces.map { TemplateKeys.partsOf(groupId) + sha256(it).toHexString() }
    keys.zip(pieces).forEach { (key, piece) -> upload(key, gzip(piece).inputStream()) }
    val list =
        TemplateManifest
            .newBuilder()
            .addAllFiles(contents.map { (path, content) -> file(path, content.size.toLong()) })
            .addAllParts(pieces.map(::part))
            .addAllEmptyDirectories(emptyDirectories)
            .setBackground(background)
            .build()
            .toByteArray()
            .let(::gzip)
    val key = TemplateKeys.of(groupId, id).replace(".tar.gz", ".parts")
    upload(key, list.inputStream())
    return SavedInParts(key, sha256(list).toHexString(), list.size.toLong(), keys.distinct())
}

private fun file(
    path: String,
    sizeBytes: Long,
) = TemplateFile
    .newBuilder()
    .setPath(path)
    .setSizeBytes(sizeBytes)
    .build()

private fun part(content: ByteArray) =
    TemplatePart
        .newBuilder()
        .setSha256(ByteString.copyFrom(sha256(content)))
        .setSizeBytes(content.size)
        .build()

private fun sha256(content: ByteArray) = MessageDigest.getInstance("SHA-256").digest(content)

private fun gzip(content: ByteArray) =
    ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(content) } }.toByteArray()
