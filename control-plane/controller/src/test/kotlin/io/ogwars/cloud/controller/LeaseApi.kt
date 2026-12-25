package io.ogwars.cloud.controller

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.fabric8.kubernetes.api.model.coordination.v1.Lease
import io.fabric8.kubernetes.client.Config
import io.fabric8.kubernetes.client.ConfigBuilder
import io.fabric8.kubernetes.client.KubernetesClient
import io.fabric8.kubernetes.client.KubernetesClientBuilder
import io.fabric8.kubernetes.client.utils.KubernetesSerialization
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/** An API server that knows one Lease, behind a front of its own per client, so one client alone can lose it. */
class LeaseApi {
    private val json = KubernetesSerialization()
    private var lease: Lease? = null
    private var version = 0

    @Synchronized
    private fun handle(exchange: HttpExchange): String? {
        val body = exchange.requestBody.readAllBytes()
        if (exchange.requestMethod != "GET") {
            lease =
                json.unmarshal(body.inputStream(), Lease::class.java).apply {
                    metadata.resourceVersion = (++version).toString()
                }
        }
        return lease?.let(json::asJson)
    }

    inner class Front : AutoCloseable {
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
                executor = this@Front.executor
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
            val answer = handle(exchange)
            val bytes = (answer ?: NOT_FOUND).toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(if (answer == null) 404 else 200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
    }

    private companion object {
        const val ANY_PORT = 0
        const val NOT_FOUND =
            """{"kind":"Status","apiVersion":"v1","status":"Failure","reason":"NotFound","code":404}"""
    }
}
