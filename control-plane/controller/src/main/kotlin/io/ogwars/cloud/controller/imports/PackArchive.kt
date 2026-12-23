package io.ogwars.cloud.controller.imports

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPOutputStream

/** A file does not have the size it announced. */
class WrongSizeException(
    path: String,
    sizeBytes: Long,
) : IOException("$path does not have its $sizeBytes bytes")

/**
 * Writes a template's `.tar.gz` (D-0274). Nothing in it depends on when or where it is written, so two controllers that
 * import the same pack store the same bytes.
 */
class PackArchive(
    target: OutputStream,
) : Closeable {
    private val tar =
        TarArchiveOutputStream(GZIPOutputStream(target), Charsets.UTF_8.name()).apply {
            setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
            setAddPaxHeadersForNonAsciiNames(true)
        }

    /** Closes [content], which must hold exactly [sizeBytes]; if not, this throws [WrongSizeException]. */
    fun add(
        path: String,
        sizeBytes: Long,
        content: InputStream,
    ) {
        val entry =
            TarArchiveEntry(path).apply {
                size = sizeBytes
                mode = FILE_MODE
                setModTime(0L)
                setIds(0, 0)
                setNames("", "")
            }
        content.use {
            tar.putArchiveEntry(entry)
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var left = sizeBytes
            while (true) {
                val read = it.read(buffer)
                if (read < 0) break
                left -= read
                if (left < 0) throw WrongSizeException(path, sizeBytes)
                tar.write(buffer, 0, read)
            }
            if (left > 0) throw WrongSizeException(path, sizeBytes)
            tar.closeArchiveEntry()
        }
    }

    override fun close() = tar.close()

    private companion object {
        const val FILE_MODE = 0b110_100_100
    }
}
