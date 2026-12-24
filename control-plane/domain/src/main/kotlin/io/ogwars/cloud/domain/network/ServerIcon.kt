package io.ogwars.cloud.domain.network

import java.nio.ByteBuffer
import java.util.Base64
import java.util.zip.CRC32

/** The only size Minecraft shows in its server list, in pixels. */
private const val ICON_SIDE = 64

/** Holds every 64 × 64 PNG, even one that does not compress: 16 KiB of pixels and the format around them. */
private const val MAX_ICON_BYTES = 17 * 1024
private const val MAX_BASE64_CHARS = (MAX_ICON_BYTES + 2) / 3 * 4

private val PNG_SIGNATURE = 0x89504e470d0a1a0auL.toLong()
private const val HEADER_CHUNK = 0x49484452 // IHDR
private const val PIXEL_CHUNK = 0x49444154 // IDAT
private const val END_CHUNK = 0x49454e44 // IEND
private const val TYPE_BYTES = 4
private const val CHECKSUM_BYTES = 4

/** Refuses [base64] unless Minecraft can show it as the server icon: a complete 64 × 64 PNG (D-0291). */
fun requireServerIcon(base64: String) {
    require(base64.length <= MAX_BASE64_CHARS) { "serverIcon: larger than ${MAX_ICON_BYTES / 1024} KiB" }
    val png =
        try {
            Base64.getDecoder().decode(base64)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("serverIcon: not a PNG in base64", e)
        }
    val chunks = requireNotNull(pngChunks(png)) { "serverIcon: not a PNG, or a damaged one" }
    val header = chunks.first().data
    val width = header.getInt()
    val height = header.getInt()
    require(width == ICON_SIDE && height == ICON_SIDE) {
        "serverIcon: must be $ICON_SIDE × $ICON_SIDE pixels, not ${width.toUInt()} × ${height.toUInt()}"
    }
}

private class PngChunk(
    val type: Int,
    val data: ByteBuffer,
)

/** The chunks of a whole PNG from its header to its end, each with a right checksum; null for anything else. */
private fun pngChunks(png: ByteArray): List<PngChunk>? {
    val rest = ByteBuffer.wrap(png)
    if (rest.remaining() < Long.SIZE_BYTES || rest.getLong() != PNG_SIGNATURE) return null
    val chunks = mutableListOf<PngChunk>()
    while (chunks.lastOrNull()?.type != END_CHUNK) {
        chunks += nextChunk(rest) ?: return null
    }
    val whole = !rest.hasRemaining() && chunks.any { it.type == PIXEL_CHUNK }
    return chunks.takeIf { whole && it.first().isHeader() }
}

private fun PngChunk.isHeader() = type == HEADER_CHUNK && data.remaining() >= 2 * Int.SIZE_BYTES

private fun nextChunk(rest: ByteBuffer): PngChunk? {
    if (rest.remaining() < Int.SIZE_BYTES) return null
    val length = rest.getInt()
    if (length < 0 || rest.remaining() - TYPE_BYTES - CHECKSUM_BYTES < length) return null
    val checksum = CRC32().apply { update(rest.slice(rest.position(), TYPE_BYTES + length)) }
    val chunk = PngChunk(rest.getInt(), rest.slice(rest.position(), length))
    rest.position(rest.position() + length)
    return chunk.takeIf { rest.getInt() == checksum.value.toInt() }
}
