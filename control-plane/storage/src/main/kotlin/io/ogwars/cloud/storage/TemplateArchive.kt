package io.ogwars.cloud.storage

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
class TemplateArchive(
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
        content.use {
            addNext(path, sizeBytes, it)
            if (it.read() >= 0) throw WrongSizeException(path, sizeBytes)
        }
    }

    /** Takes the next [sizeBytes] of [content], which stays open for the files after this one. */
    fun addNext(
        path: String,
        sizeBytes: Long,
        content: InputStream,
    ) {
        tar.putArchiveEntry(entry(path, FILE_MODE).apply { size = sizeBytes })
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var left = sizeBytes
        while (left > 0) {
            val read = content.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            if (read < 0) throw WrongSizeException(path, sizeBytes)
            tar.write(buffer, 0, read)
            left -= read
        }
        tar.closeArchiveEntry()
    }

    fun addDirectory(path: String) {
        tar.putArchiveEntry(entry("$path/", DIRECTORY_MODE))
        tar.closeArchiveEntry()
    }

    private fun entry(
        path: String,
        permissions: Int,
    ) = TarArchiveEntry(path).apply {
        mode = permissions
        setModTime(0L)
        setIds(0, 0)
        setNames("", "")
    }

    override fun close() = tar.close()

    private companion object {
        const val FILE_MODE = 0b110_100_100
        const val DIRECTORY_MODE = 0b111_101_101
    }
}
