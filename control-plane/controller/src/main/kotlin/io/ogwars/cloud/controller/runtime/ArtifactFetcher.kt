package io.ogwars.cloud.controller.runtime

import io.ogwars.cloud.controller.config.RuntimeProperties
import org.springframework.stereotype.Component
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Opens a third-party file for download; the caller verifies its hash ([VerifiedDownloads]). */
fun interface ArtifactFetcher {
    fun open(url: URI): InputStream
}

/** The server answered, but not with the file. */
class HttpStatusException(
    url: URI,
    val status: Int,
) : IOException("Downloading $url failed with HTTP $status")

@Component
class HttpArtifactFetcher(
    private val properties: RuntimeProperties,
) : ArtifactFetcher {
    private val http =
        HttpClient
            .newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(properties.downloadTimeout)
            .build()

    override fun open(url: URI): InputStream {
        val request =
            HttpRequest
                .newBuilder(url)
                .timeout(properties.downloadTimeout)
                .header("User-Agent", USER_AGENT)
                .build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofInputStream())
        if (response.statusCode() != OK) {
            response.body().close()
            throw HttpStatusException(url, response.statusCode())
        }
        return TimedBody(url, response.body(), properties.transferTimeout)
    }

    /** The client's own timeout ends with the headers, so this one closes the body, which ends a waiting read. */
    private class TimedBody(
        private val url: URI,
        body: InputStream,
        private val timeout: Duration,
    ) : FilterInputStream(body) {
        @Volatile
        private var late = false
        private val cut =
            CompletableFuture.runAsync({
                late = true
                body.close()
            }, CompletableFuture.delayedExecutor(timeout.toMillis(), TimeUnit.MILLISECONDS))

        override fun read(): Int = inTime { super.read() }

        override fun read(
            target: ByteArray,
            offset: Int,
            length: Int,
        ): Int = inTime { super.read(target, offset, length) }

        override fun close() {
            cut.cancel(false)
            super.close()
        }

        private fun inTime(read: () -> Int): Int =
            try {
                read()
            } catch (e: IOException) {
                throw if (late) IOException("Downloading $url took longer than $timeout", e) else e
            }
    }

    private companion object {
        const val OK = 200

        // Modrinth asks API clients to identify themselves.
        const val USER_AGENT = "ogcloud-controller (github.com/Jevzo/ogcloud)"
    }
}
