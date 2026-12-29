package io.ogwars.cloud.api.web

import jakarta.servlet.http.HttpServletResponse
import org.apache.catalina.connector.ClientAbortException
import java.io.OutputStream

/** Sends [what] as [write] writes it; the headers have to be set before. */
fun HttpServletResponse.sendFile(
    what: String,
    write: (OutputStream) -> Unit,
) {
    try {
        write(outputStream)
    } catch (_: ClientAbortException) {
        // Whoever asked for it went away, so there is nobody to tell.
    } catch (e: Exception) {
        // What is announced as a file, a browser would save, the error in it too.
        if (!isCommitted) reset()
        throw DownloadFailedException("$what could not be sent", e)
    }
}
