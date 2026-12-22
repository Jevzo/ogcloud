package io.ogwars.cloud.controller.runtime

import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path

/** The bytes at [url] are not the ones expected. */
class HashMismatchException(
    url: URI,
    algorithm: String,
    actual: String,
    expected: String,
) : IOException("$url has $algorithm $actual, expected $expected")

class DownloadTooLargeException(
    url: URI,
    maxBytes: Long,
) : IOException("$url is larger than $maxBytes bytes")

/** Downloads once to a temporary file and checks its hashes, so exactly the verified bytes are used. */
class VerifiedDownloads(
    private val fetcher: ArtifactFetcher,
) {
    /** [hashes] by algorithm ([Digests]); a download above [maxBytes] is cut off with [DownloadTooLargeException]. */
    fun <T> use(
        url: URI,
        hashes: Map<String, String>,
        maxBytes: Long = Long.MAX_VALUE,
        use: (Path) -> T,
    ): T {
        val file = Files.createTempFile("ogcloud-download-", null)
        try {
            fetcher.open(url).use { source -> copy(source, file, maxBytes, url) }
            val actual = Digests.of(Files.newInputStream(file), hashes.keys)
            hashes.forEach { (algorithm, expected) ->
                val found = actual.getValue(algorithm)
                if (found != expected) throw HashMismatchException(url, algorithm, found, expected)
            }
            return use(file)
        } finally {
            Files.deleteIfExists(file)
        }
    }

    private fun copy(
        source: InputStream,
        file: Path,
        maxBytes: Long,
        url: URI,
    ) {
        Files.newOutputStream(file).use { target ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var copied = 0L
            while (true) {
                val read = source.read(buffer)
                if (read < 0) break
                copied += read
                if (copied > maxBytes) throw DownloadTooLargeException(url, maxBytes)
                target.write(buffer, 0, read)
            }
        }
    }
}
