package io.ogwars.cloud.api.web

import io.ogwars.cloud.domain.store.ObjectStore
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import org.springframework.util.unit.DataSize
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

class UploadsTest {
    private val running = CountDownLatch(Uploads.MAX_AT_ONCE)
    private val end = CountDownLatch(1)
    private val objects =
        mockk<ObjectStore> {
            every { upload(any(), any()) } answers {
                running.countDown()
                end.await()
            }
        }
    private val uploads = Uploads(objects)

    private fun store() = uploads.store("a", "file".byteInputStream(), -1, DataSize.ofKilobytes(1), 1) {}

    @Test
    fun `more uploads than fit in memory are refused until one ends`() {
        Executors.newVirtualThreadPerTaskExecutor().use { threads ->
            val stored = List(Uploads.MAX_AT_ONCE) { threads.submit(::store) }
            running.await()

            shouldThrow<TooManyUploadsException> { store() }

            end.countDown()
            stored.forEach { it.get() }
        }
        store().sizeBytes shouldBe 0
    }
}
