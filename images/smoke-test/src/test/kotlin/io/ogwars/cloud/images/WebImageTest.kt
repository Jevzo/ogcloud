package io.ogwars.cloud.images

import com.github.dockerjava.api.model.Capability
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import org.testcontainers.Testcontainers
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.utility.DockerImageName
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The web image (D-0214) serves the dashboard as the chart runs it: read-only, every capability dropped. Every route
 * is index.html with a fresh CSP nonce (D-0219), and the hashed assets are cached for good. What belongs to the API it
 * passes on, since Traefik reaches nothing else of OgCloud (D-0376).
 */
class WebImageTest {
    private val http = HttpClient.newHttpClient()

    @Test
    fun `routes get index html with a fresh nonce that the CSP names`() {
        web().use { web ->
            val first = get(web, "/servers/0195b1d2")
            val second = get(web, "/")

            first.statusCode() shouldBe OK
            val nonce = nonceOf(first)
            first.body() shouldContain """<meta name="csp-nonce" content="$nonce" />"""
            nonceOf(second) shouldNotBe nonce
            val policy = first.headers().firstValue(CSP).orElse("")
            policy shouldContain "script-src 'self';"
            policy shouldContain "frame-ancestors 'none'"
            policy shouldContain "img-src 'self' data: https://mc-heads.net;"
            policy shouldContain "media-src 'self';"
            policy shouldContain "connect-src 'self' https://api.modrinth.com;"
            first.headers().firstValue("Cache-Control").orElse("") shouldBe "no-store"
            first.headers().firstValue("X-Content-Type-Options").orElse("") shouldBe "nosniff"
        }
    }

    @Test
    fun `the health check answers without the page, which goes out only with its CSP`() {
        web().use { web ->
            val health = get(web, "/healthz")

            health.statusCode() shouldBe OK
            health.body() shouldBe ""
        }
    }

    @Test
    fun `hashed assets are cached for a year`() {
        web().use { web ->
            val script =
                SCRIPT.find(get(web, "/").body())?.groupValues?.get(1) ?: error("index.html loads no script")
            val asset = get(web, script)

            asset.statusCode() shouldBe OK
            asset.headers().firstValue("Cache-Control").orElse("") shouldContain "immutable"
        }
    }

    // The browser gets that software too, so its licences are where the pages come from (D-0360).
    @Test
    fun `the page's own list of third-party software is served as text`() {
        web().use { web ->
            val list = get(web, "/third-party.txt")

            list.headers().firstValue("Content-Type").orElse("") shouldContain "text/plain"
            list.body() shouldContain "\nreact-dom "
        }
    }

    // During a rollout a pod of the old release is asked for the new one's files; a kept 404 left the page blank for a year.
    @Test
    fun `an asset of another release is not found, and no browser remembers that`() {
        web().use { web ->
            val missing = get(web, "/assets/index-NEXT.js")

            missing.statusCode() shouldBe NOT_FOUND
            missing.headers().firstValue("Cache-Control").orElse("") shouldBe "no-store"
            missing.headers().firstValue("X-Content-Type-Options").orElse("") shouldBe "nosniff"
        }
    }

    @Test
    fun `the API's paths go to the API, and no other`() {
        withApi({ it.answer(OK, it.requestURI.toString()) }) { web ->
            val passedOn =
                listOf(
                    "/api/v1/me?a=b%2Fc",
                    "/oauth2/token",
                    "/.well-known/jwks",
                    "/login",
                    "/login/state",
                    "/webauthn/x",
                )
            passedOn.forEach { path -> get(web, path).body() shouldBe path }

            listOf("/", "/apis", "/login-help", "/servers/api/x").forEach { path ->
                get(web, path).body() shouldContain "csp-nonce"
            }
        }
    }

    // The API sets headers of its own, and a page of the login must not get the dashboard's policy beside them.
    @Test
    fun `an answer of the API comes back as it is`() {
        withApi({ exchange ->
            exchange.responseHeaders.add("X-Frame-Options", "SAMEORIGIN")
            exchange.responseHeaders.add("Cache-Control", "no-cache")
            exchange.answer(CONFLICT, "stale")
        }) { web ->
            val answer = get(web, "/api/v1/groups/lobby")

            answer.statusCode() shouldBe CONFLICT
            answer.body() shouldBe "stale"
            answer.headers().allValues("X-Frame-Options") shouldBe listOf("SAMEORIGIN")
            answer.headers().allValues("Cache-Control") shouldBe listOf("no-cache")
            listOf(CSP, "Server", "Via").forEach { answer.headers().allValues(it).shouldBeEmpty() }
        }
    }

    // The API's limits count by the visitor's address (D-0108), which Traefik names.
    @Test
    fun `the API hears of the visitor what Traefik says`() {
        val seen = mutableMapOf<String, List<String>>()
        withApi({ exchange ->
            exchange.requestHeaders.forEach { (name, values) -> seen[name.lowercase()] = values.toList() }
            exchange.answer(OK, "")
        }) { web ->
            get(
                web,
                "/api/v1/me",
                "X-Forwarded-For" to VISITOR,
                "X-Forwarded-Proto" to "https",
                "X-Forwarded-Host" to HOST,
            )

            val addresses = seen.getValue("x-forwarded-for").single().split(", ")
            addresses shouldHaveSize 2
            addresses.first() shouldBe VISITOR
            seen["x-forwarded-proto"] shouldBe listOf("https")
            seen["x-forwarded-host"] shouldBe listOf(HOST)
        }
    }

    // The dashboard's live events (D-0105): the first one has to be there while the stream goes on.
    @Test
    fun `an event stream arrives piece by piece`() {
        val firstRead = CountDownLatch(1)
        withApi({ exchange ->
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(OK, 0)
            exchange.responseBody.use { body ->
                body.write("data: 1\n\n".toByteArray())
                body.flush()
                check(firstRead.await(PATIENCE_SECONDS, TimeUnit.SECONDS)) { "the first event was held back" }
                body.write("data: 2\n\n".toByteArray())
            }
        }) { web ->
            val lines =
                http
                    .send(
                        request(web, "/api/v1/events").build(),
                        HttpResponse.BodyHandlers.ofLines(),
                    ).body()
                    .iterator()

            lines.next() shouldBe "data: 1"
            firstRead.countDown()
            lines.asSequence().toList() shouldBe listOf("", "data: 2", "")
        }
    }

    @Test
    fun `a large upload passes through`() {
        withApi({ exchange ->
            exchange.answer(
                OK,
                exchange.requestBody
                    .use { body ->
                        body.transferTo(OutputStream.nullOutputStream())
                    }.toString(),
            )
        }) { web ->
            val piece = HttpRequest.BodyPublishers.ofByteArray(ByteArray(PIECE_BYTES))
            val body = HttpRequest.BodyPublishers.concat(*Array(MORE_THAN_MEMORY) { piece })
            val answer =
                http.send(
                    request(web, "/api/v1/upload").POST(body).build(),
                    HttpResponse.BodyHandlers.ofString(),
                )

            answer.body() shouldBe "${MORE_THAN_MEMORY.toLong() * PIECE_BYTES}"
        }
    }

    @Test
    fun `a refused upload still says why`() {
        withApi({ exchange ->
            exchange.answer(TOO_LARGE, "too large")
            exchange.responseBody.flush()
            // As Tomcat does: it answers, takes 2 MB more and then closes the connection.
            exchange.requestBody.readNBytes(SWALLOWED_BYTES)
        }) { web ->
            val address =
                web.containerInfo.networkSettings.networks.values
                    .first()
                    .ipAddress
            neighbour().use { sender ->
                repeat(REFUSALS) {
                    sender.execInContainer("bash", "-c", UPLOAD, "upload", address).stdout shouldEndWith
                        "\r\n\r\ntoo large"
                }
            }
        }
    }

    @Test
    fun `without the API the page is still there, and its calls fail as an outage`() {
        web(mapOf(UPSTREAM to "127.0.0.1:1")).use { web ->
            get(web, "/").statusCode() shouldBe OK
            get(web, "/healthz").statusCode() shouldBe OK
            get(web, "/api/v1/me").statusCode() shouldBe BAD_GATEWAY
        }
    }

    // One for a case's files works for an hour, and whoever may read the logs need not see those (D-0365).
    @Test
    fun `a call that fails is logged without its ticket`() {
        web(mapOf(UPSTREAM to "127.0.0.1:1")).use { web ->
            get(web, "/api/v1/case-files?part=1&ticket=$TICKET").statusCode() shouldBe BAD_GATEWAY

            web.logs shouldContain "/api/v1/case-files?part=1"
            web.logs shouldNotContain TICKET
        }
    }

    /** Runs the web image in front of a stand-in for the API that answers with [answer]. */
    private fun withApi(
        answer: (HttpExchange) -> Unit,
        test: (GenericContainer<*>) -> Unit,
    ) {
        val api = HttpServer.create(InetSocketAddress(0), 0)
        Executors.newVirtualThreadPerTaskExecutor().use { threads ->
            api.executor = threads
            api.createContext("/") { exchange -> exchange.use(answer) }
            api.start()
            try {
                Testcontainers.exposeHostPorts(api.address.port)
                web(mapOf(UPSTREAM to "host.testcontainers.internal:${api.address.port}")).use(test)
            } finally {
                api.stop(0)
            }
        }
    }

    private fun HttpExchange.answer(
        status: Int,
        body: String,
    ) {
        val bytes = body.toByteArray()
        sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        responseBody.write(bytes)
    }

    private fun web(environment: Map<String, String> = emptyMap()): GenericContainer<*> =
        GenericContainer(DockerImageName.parse(imageOf("web")))
            .withExposedPorts(PORT)
            .withEnv(environment)
            .withTmpFs(mapOf("/tmp" to "rw"))
            .withCreateContainerCmdModifier { command ->
                command.hostConfig
                    ?.withReadonlyRootfs(true)
                    ?.withMemory(MEMORY_BYTES)
                    ?.withMemorySwap(MEMORY_BYTES)
                    ?.withSysctls(BUFFERS)
                    ?.withCapDrop(Capability.ALL)
                    ?.withSecurityOpts(listOf("no-new-privileges"))
            }.waitingFor(Wait.forHttp("/healthz"))
            .also { it.start() }

    // Docker Desktop's port forwarding loses answers that come before an upload's end, so this one sends from inside.
    private fun neighbour(): GenericContainer<*> =
        GenericContainer(System.getProperty("ogcloud.image.valkey"))
            .withCreateContainerCmdModifier { it.withEntrypoint("sleep", "infinity") }
            .also { it.start() }

    private fun get(
        web: GenericContainer<*>,
        path: String,
        vararg headers: Pair<String, String>,
    ): HttpResponse<String> {
        val request = request(web, path).GET()
        headers.forEach { (name, value) -> request.header(name, value) }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun request(
        web: GenericContainer<*>,
        path: String,
    ): HttpRequest.Builder =
        HttpRequest
            .newBuilder(URI("http://${web.host}:${web.getMappedPort(PORT)}$path"))
            .timeout(Duration.ofMinutes(ANSWER_MINUTES))

    private fun nonceOf(response: HttpResponse<String>): String =
        NONCE.find(response.headers().firstValue(CSP).orElse(""))?.groupValues?.get(1)
            ?: error("The CSP names no nonce")

    private companion object {
        const val PORT = 8080
        const val OK = 200
        const val NOT_FOUND = 404
        const val CONFLICT = 409
        const val TOO_LARGE = 413
        const val BAD_GATEWAY = 502
        const val UPSTREAM = "OGCLOUD_API_ADDRESS"
        const val VISITOR = "203.0.113.7"
        const val HOST = "cloud.example.com"
        const val PATIENCE_SECONDS = 10L
        const val ANSWER_MINUTES = 2L
        const val TICKET = "aGlkZGVu"

        /** The chart's limit (`web.resources`), which an upload held back in memory would break. */
        const val MEMORY_BYTES = 256L * 1024 * 1024

        /** How much of a connection the chart lets the kernel hold (`ogcloud.caddyPod`, D-0387). */
        val BUFFERS =
            mapOf("net.ipv4.tcp_rmem" to "4096 131072 1048576", "net.ipv4.tcp_wmem" to "4096 16384 1048576")

        const val PIECE_BYTES = 64 * 1024 * 1024
        const val MORE_THAN_MEMORY = 5
        const val REFUSALS = 10
        const val SWALLOWED_BYTES = 2 * 1024 * 1024

        /** Reads the answer while it still sends, as browsers and Traefik do. */
        const val UPLOAD =
            "exec 3<>/dev/tcp/\$1/$PORT; " +
                "printf 'POST /api/v1/upload HTTP/1.1\\r\\nHost: $HOST\\r\\n" +
                "Content-Length: $PIECE_BYTES\\r\\n\\r\\n' >&3; " +
                "head -c $PIECE_BYTES /dev/zero >&3 & timeout $PATIENCE_SECONDS cat <&3"
        const val CSP = "Content-Security-Policy"
        val NONCE = Regex("'nonce-([^']+)'")
        val SCRIPT = Regex("""<script type="module" crossorigin src="([^"]+)">""")
    }
}
