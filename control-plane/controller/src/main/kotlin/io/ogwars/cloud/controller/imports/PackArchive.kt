package io.ogwars.cloud.controller.imports

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPOutputStream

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

    /** [content] must hold exactly [sizeBytes]; it is closed. */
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
            it.transferTo(tar)
            tar.closeArchiveEntry()
        }
    }

    override fun close() = tar.close()

    private companion object {
        const val FILE_MODE = 0b110_100_100
    }
}
