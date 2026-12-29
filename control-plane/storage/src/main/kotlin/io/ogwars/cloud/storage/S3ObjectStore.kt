package io.ogwars.cloud.storage

import io.ogwars.cloud.domain.store.ObjectStore
import io.ogwars.cloud.domain.store.StoredObject
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.CompletedMultipartUpload
import software.amazon.awssdk.services.s3.model.CompletedPart
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors

class S3ObjectStore(
    private val settings: S3Settings,
) : ObjectStore,
    AutoCloseable {
    private val credentials =
        StaticCredentialsProvider.create(
            AwsBasicCredentials.create(settings.accessKey, settings.secretKey),
        )

    private val s3: S3Client =
        S3Client
            .builder()
            .endpointOverride(settings.endpoint)
            .region(Region.of(settings.region))
            .credentialsProvider(credentials)
            .forcePathStyle(settings.pathStyle)
            // S3-compatible stores do not all support the SDK's newer default checksums.
            .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
            .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
            .build()

    override fun upload(
        key: String,
        content: InputStream,
    ) {
        val first = content.readNBytes(settings.partSizeBytes)
        if (first.size < settings.partSizeBytes) {
            calling("Upload of $key") {
                s3.putObject({ it.bucket(settings.bucket).key(key) }, RequestBody.fromBytes(first))
            }
            return
        }
        uploadInParts(key, first, content)
    }

    // Holds one part in memory at a time, so archives of any size stream through.
    private fun uploadInParts(
        key: String,
        first: ByteArray,
        rest: InputStream,
    ) {
        val uploadId =
            calling("Upload of $key") {
                s3.createMultipartUpload { it.bucket(settings.bucket).key(key) }.uploadId()
            }
        try {
            val parts = mutableListOf<CompletedPart>()
            var chunk = first
            while (chunk.isNotEmpty()) {
                val number = parts.size + 1
                val etag =
                    s3
                        .uploadPart(
                            {
                                it
                                    .bucket(settings.bucket)
                                    .key(key)
                                    .uploadId(uploadId)
                                    .partNumber(number)
                            },
                            RequestBody.fromBytes(chunk),
                        ).eTag()
                parts +=
                    CompletedPart
                        .builder()
                        .partNumber(number)
                        .eTag(etag)
                        .build()
                chunk = rest.readNBytes(settings.partSizeBytes)
            }
            s3.completeMultipartUpload {
                it
                    .bucket(
                        settings.bucket,
                    ).key(key)
                    .uploadId(uploadId)
                    .multipartUpload(CompletedMultipartUpload.builder().parts(parts).build())
            }
        } catch (e: Exception) {
            val failure = StorageException("Upload of $key failed", e)
            // The same outage often fails the abort too; the original cause matters more, and the cleanup loop retries.
            runCatching { s3.abortMultipartUpload { it.bucket(settings.bucket).key(key).uploadId(uploadId) } }
                .onFailure(failure::addSuppressed)
            throw failure
        }
    }

    override fun download(
        key: String,
        target: OutputStream,
        range: LongRange?,
    ) {
        val content =
            calling("Download of $key") {
                s3.getObject { request ->
                    request.bucket(settings.bucket).key(key)
                    range?.let { request.range("bytes=${it.first}-${it.last}") }
                }
            }
        try {
            content.transferTo(target)
        } catch (e: IOException) {
            // Closing alone would read the rest first, gigabytes of it, for a target that is gone.
            content.abort()
            throw e
        }
        content.close()
    }

    override fun head(key: String): StoredObject? =
        try {
            calling("Reading the size of $key") {
                val head = s3.headObject { it.bucket(settings.bucket).key(key) }
                StoredObject(key, head.contentLength(), head.lastModified())
            }
        } catch (e: StorageException) {
            if (e.cause is NoSuchKeyException) null else throw e
        }

    override fun each(
        prefix: String,
        action: (StoredObject) -> Unit,
    ) = calling("Listing $prefix") {
        s3
            .listObjectsV2Paginator { it.bucket(settings.bucket).prefix(prefix) }
            .contents()
            .forEach { action(StoredObject(it.key(), it.size(), it.lastModified())) }
    }

    override fun foldersIn(prefix: String): Set<String> =
        calling("Listing the folders in $prefix") {
            s3
                .listObjectsV2Paginator { it.bucket(settings.bucket).prefix(prefix).delimiter(FOLDER_END) }
                .commonPrefixes()
                .mapTo(LinkedHashSet()) { it.prefix().removePrefix(prefix).removeSuffix(FOLDER_END) }
        }

    override fun delete(key: String) {
        calling("Deleting $key") { s3.deleteObject { it.bucket(settings.bucket).key(key) } }
    }

    // One by one: a request that deletes many needs a checksum, and S3-compatible stores do not agree on which.
    override fun deleteAll(keys: Collection<String>) {
        val deleted =
            Executors.newFixedThreadPool(DELETES_AT_ONCE, Thread.ofVirtual().factory()).use { pool ->
                pool.invokeAll(keys.map { key -> Callable { delete(key) } })
            }
        try {
            deleted.forEach { it.get() }
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }

    override fun abortStaleUploads(cutoff: Instant): Int {
        val stale =
            calling("Listing unfinished uploads") {
                s3
                    .listMultipartUploadsPaginator { it.bucket(settings.bucket) }
                    .uploads()
                    .filter { it.initiated().isBefore(cutoff) }
            }
        // One that cannot be ended does not keep the others.
        val failures =
            stale.mapNotNull { upload ->
                runCatching {
                    calling("Ending the unfinished upload of ${upload.key()}") {
                        s3.abortMultipartUpload {
                            it.bucket(settings.bucket).key(upload.key()).uploadId(upload.uploadId())
                        }
                    }
                }.exceptionOrNull()
            }
        failures.firstOrNull()?.let { first ->
            failures.drop(1).forEach(first::addSuppressed)
            throw first
        }
        return stale.size
    }

    override fun close() = s3.close()

    private fun <T> calling(
        what: String,
        call: () -> T,
    ): T =
        try {
            call()
        } catch (e: SdkException) {
            throw StorageException("$what failed", e)
        }

    private companion object {
        const val FOLDER_END = "/"
        const val DELETES_AT_ONCE = 16
    }
}

class StorageException(
    message: String,
    cause: Throwable,
) : RuntimeException(message, cause)
