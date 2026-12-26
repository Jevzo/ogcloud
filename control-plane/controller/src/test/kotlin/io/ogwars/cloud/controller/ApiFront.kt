package io.ogwars.cloud.controller

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.fabric8.kubernetes.client.Config
import io.fabric8.kubernetes.client.ConfigBuilder
import io.fabric8.kubernetes.client.KubernetesClient
import io.fabric8.kubernetes.client.KubernetesClientBuilder
import java.net.HttpURLConnection.HTTP_CONFLICT
import java.net.HttpURLConnection.HTTP_NOT_FOUND
import java.net.HttpURLConnection.HTTP_OK
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/** Thrown by a handler whose caller wrote over a version it had not read. */
class StaleWrite : Exception()

/**
 * An HTTP front that [handle] answers behind, in JSON, with 404 for null or 409 for a [StaleWrite]; it can hang, or go
 * away and come back.
 */
class ApiFront(
    private val handle: (HttpExchange) -> String?,
) : AutoCloseable {
    private val executor = Executors.newVirtualThreadPerTaskExecutor()
    private var server = listen(ANY_PORT)
    private val port = server.address.port

    @Volatile
    private var hanging: CountDownLatch? = null

    fun client(): KubernetesClient {
        val config: Config = ConfigBuilder(Config.empty()).withMasterUrl("http://127.0.0.1:$port").build()
        return KubernetesClientBuilder().withConfig(config).build()
    }

    fun hang() {
        hanging = CountDownLatch(1)
    }

    fun refuse() = server.stop(0)

    fun answer() {
        hanging?.countDown() ?: run { server = listen(port) }
        hanging = null
    }

    override fun close() {
        hanging?.countDown()
        server.stop(0)
        executor.close()
    }

    private fun listen(port: Int): HttpServer =
        HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0).apply {
            executor = this@ApiFront.executor
            createContext("/", ::serve)
            start()
        }

    private fun serve(exchange: HttpExchange) {
        hanging?.let {
            // Too late for the client by then; a real server does not answer such a request either.
            it.await()
            exchange.close()
            return
        }
        val (code, answer) =
            try {
                handle(exchange)?.let { HTTP_OK to it } ?: (HTTP_NOT_FOUND to failure("NotFound", HTTP_NOT_FOUND))
            } catch (_: StaleWrite) {
                HTTP_CONFLICT to failure("Conflict", HTTP_CONFLICT)
            }
        val bytes = answer.toByteArray()
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(code, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun failure(
        reason: String,
        code: Int,
    ) = """{"kind":"Status","apiVersion":"v1","status":"Failure","reason":"$reason","code":$code}"""

    private companion object {
        const val ANY_PORT = 0
    }
}
