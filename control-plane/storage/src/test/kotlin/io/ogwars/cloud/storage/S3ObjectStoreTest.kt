package io.ogwars.cloud.storage

import com.sun.net.httpserver.HttpServer
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.testcontainers.containers.GenericContainer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class S3ObjectStoreTest {
    private val seaweed: GenericContainer<*> = seaweedFsContainer().also { it.start() }
    private val endpoint = seaweed.s3Endpoint()
    private val admin = seaweed.s3Admin().also { client -> client.createBucket { it.bucket(BUCKET) } }

    private val store = S3ObjectStore(settings(TEST_SECRET_KEY))

    @AfterAll
    fun stop() {
        store.close()
        admin.close()
        seaweed.stop()
    }

    @Test
    fun `small objects round-trip and can be listed, inspected and deleted`() {
        store.upload("templates/lobby/1.tar.gz", "hello".byteInputStream())

        download("templates/lobby/1.tar.gz") shouldBe "hello".toByteArray().toList()
        store.head("templates/lobby/1.tar.gz")?.sizeBytes shouldBe 5
        store.list("templates/lobby/").map { it.key } shouldContainExactly listOf("templates/lobby/1.tar.gz")

        store.delete("templates/lobby/1.tar.gz")
        store.head("templates/lobby/1.tar.gz") shouldBe null
    }

    @Test
    fun `a part of an object can be read, up to its last byte`() {
        store.upload("case-files/1/2", "0123456789".byteInputStream())

        listOf(
            0L..0L,
            2L..5L,
            9L..9L,
            0L..9L,
        ).map { download("case-files/1/2", it).toByteArray().decodeToString() } shouldBe
            listOf("0", "2345", "9", "0123456789")
    }

    @Test
    fun `folders are named once, and many objects go at once`() {
        val parts = (1..40).map { "template-parts/smp/$it" }
        (parts + "template-parts/lobby/1" + "template-parts/smp-2/deeper/1").forEach {
            store.upload(it, "x".byteInputStream())
        }

        store.foldersIn("template-parts/") shouldContainExactlyInAnyOrder listOf("lobby", "smp", "smp-2")
        store.foldersIn("nothing/") shouldBe emptySet()

        store.deleteAll(parts)
        store.list("template-parts/smp/") shouldBe emptyList()
        store.head("template-parts/lobby/1").shouldNotBeNull()
    }

    @Test
    fun `large objects are uploaded in parts`() {
        val data = Random(42).nextBytes(S3Settings.MIN_PART_SIZE * 2 + 1234)

        store.upload("templates/smp/1.tar.gz", ByteArrayInputStream(data))

        download("templates/smp/1.tar.gz") shouldBe data.toList()
    }

    // Closing the SDK's stream reads the rest first: gigabytes, for a browser that closed the tab.
    @Test
    fun `a download whose reader leaves is not read to its end`() {
        val sent = AtomicLong()
        val ended = CountDownLatch(1)
        val bucket =
            HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
                createContext("/") { exchange ->
                    try {
                        exchange.sendResponseHeaders(200, ARCHIVE_CHUNKS * CHUNK.size)
                        repeat(ARCHIVE_CHUNKS.toInt()) {
                            exchange.responseBody.write(CHUNK)
                            sent.addAndGet(CHUNK.size.toLong())
                        }
                    } finally {
                        ended.countDown()
                        exchange.close()
                    }
                }
                start()
            }
        val gone =
            object : OutputStream() {
                override fun write(byte: Int) = throw IOException("client left")
            }

        try {
            S3ObjectStore(settings(TEST_SECRET_KEY, URI("http://localhost:${bucket.address.port}"))).use {
                shouldThrowAny { it.download("templates/smp/large.tar.gz", gone) }
            }
            ended.await(WAIT_SECONDS, TimeUnit.SECONDS) shouldBe true
            sent.get() shouldBeLessThan ARCHIVE_CHUNKS * CHUNK.size / 2
        } finally {
            bucket.stop(0)
        }
    }

    @Test
    fun `stale multipart uploads are aborted`() {
        admin.createMultipartUpload { it.bucket(BUCKET).key("templates/abandoned.tar.gz") }.uploadId().shouldNotBeNull()

        store.abortStaleUploads(Instant.now().minus(Duration.ofMinutes(1))) shouldBe 0
        store.abortStaleUploads(Instant.now().plus(Duration.ofMinutes(1))) shouldBe 1
        store.abortStaleUploads(Instant.now().plus(Duration.ofMinutes(1))) shouldBe 0
    }

    @Test
    fun `an upload that cannot be ended does not keep the others`() {
        val ended = mutableListOf<String>()
        val bucket =
            HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
                createContext("/") { exchange ->
                    val stuck = "stuck" in exchange.requestURI.path
                    if (exchange.requestMethod == "DELETE" && !stuck) ended += exchange.requestURI.path
                    val answer = if (exchange.requestMethod == "GET") UNFINISHED_UPLOADS.toByteArray() else ByteArray(0)
                    val status = if (exchange.requestMethod == "DELETE" && stuck) 403 else 200
                    exchange.sendResponseHeaders(status, answer.size.toLong().takeIf { it > 0 } ?: -1)
                    exchange.responseBody.use { it.write(answer) }
                }
                start()
            }
        try {
            S3ObjectStore(settings(TEST_SECRET_KEY, URI("http://localhost:${bucket.address.port}"))).use {
                shouldThrow<StorageException> { it.abortStaleUploads(Instant.now()) }.message shouldBe
                    "Ending the unfinished upload of templates/stuck failed"
            }
            ended shouldContainExactly listOf("/$BUCKET/templates/later")
        } finally {
            bucket.stop(0)
        }
    }

    @Test
    fun `wrong credentials are rejected`() {
        S3ObjectStore(settings("wrong")).use { intruder ->
            shouldThrow<StorageException> { intruder.upload("x", "y".byteInputStream()) }.message shouldBe
                "Upload of x failed"
            shouldThrow<StorageException> { intruder.head("x") }
            shouldThrow<StorageException> { intruder.list("x") }
            shouldThrow<StorageException> { intruder.delete("x") }
            shouldThrow<StorageException> { intruder.deleteAll(listOf("x", "y")) }
        }
    }

    private fun settings(
        secret: String,
        at: URI = endpoint,
    ) = S3Settings(
        at,
        TEST_REGION,
        BUCKET,
        TEST_ACCESS_KEY,
        secret,
        pathStyle = true,
        partSizeBytes = S3Settings.MIN_PART_SIZE,
    )

    private fun download(
        key: String,
        range: LongRange? = null,
    ): List<Byte> =
        ByteArrayOutputStream()
            .also {
                store.download(key, it, range)
            }.toByteArray()
            .toList()

    private companion object {
        const val BUCKET = TEST_BUCKET
        const val WAIT_SECONDS = 10L

        /** 256 MiB in chunks of 1 MiB, more than any socket buffer takes. */
        const val ARCHIVE_CHUNKS = 256L
        val CHUNK = ByteArray(1024 * 1024)

        val UNFINISHED_UPLOADS =
            listOf("templates/stuck", "templates/later").joinToString(
                separator = "",
                prefix = "<ListMultipartUploadsResult><IsTruncated>false</IsTruncated>",
                postfix = "</ListMultipartUploadsResult>",
            ) {
                "<Upload><Key>$it</Key><UploadId>1</UploadId><Initiated>2026-01-01T00:00:00.000Z</Initiated></Upload>"
            }
    }
}
