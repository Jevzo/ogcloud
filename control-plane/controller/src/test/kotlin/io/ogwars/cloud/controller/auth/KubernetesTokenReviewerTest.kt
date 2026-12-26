package io.ogwars.cloud.controller.auth

import io.ogwars.cloud.controller.ApiFront
import io.ogwars.cloud.controller.config.GrpcAuthProperties
import io.ogwars.cloud.controller.lifecycle.MutableClock
import io.ogwars.cloud.domain.server.T0
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.Base64
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

class KubernetesTokenReviewerTest {
    private val clock = MutableClock(T0)
    private val calls = AtomicInteger()
    private var gate = CountDownLatch(0)

    @Volatile
    private var status: String? = accepted("ogcloud-controller")
    private val api =
        ApiFront {
            calls.incrementAndGet()
            gate.await()
            """{"kind":"TokenReview","apiVersion":"authentication.k8s.io/v1","status":$status}"""
        }
    private val client = api.client()
    private val reviewer = KubernetesTokenReviewer(client, GrpcAuthProperties(), clock)

    @AfterEach
    fun close() {
        gate.countDown()
        reviewer.close()
        client.close()
        api.close()
    }

    @Test
    fun `anything that is not a JWT is refused without asking the API server`() {
        reviewer.username("not-a-token") shouldBe null
        reviewer.username("a.b") shouldBe null
        reviewer.username("x".repeat(9000) + ".a.b") shouldBe null

        calls.get() shouldBe 0
    }

    @Test
    fun `an answer counts for a minute, a refusal too`() {
        reviewer.username(TOKEN) shouldBe GATEWAY
        status = """{"authenticated":false}"""
        reviewer.username(TOKEN) shouldBe GATEWAY
        reviewer.username(token(Duration.ofHours(2))) shouldBe null
        reviewer.username(token(Duration.ofHours(2))) shouldBe null
        calls.get() shouldBe 2

        clock.advance(Duration.ofMinutes(1))
        reviewer.username(TOKEN) shouldBe null
    }

    @Test
    fun `a token for another audience is refused`() {
        status = accepted("ogcloud-gateway")

        reviewer.username(TOKEN) shouldBe null
    }

    // Logins need only PostgreSQL and Valkey, so they go on while the Kubernetes API is away (D-0327).
    @Test
    fun `an accepted token stays valid for up to 15 minutes while the API server is away`() {
        val expiring = token(Duration.ofMinutes(5))
        reviewer.username(TOKEN) shouldBe GATEWAY
        reviewer.username(expiring) shouldBe GATEWAY
        api.refuse()

        clock.advance(Duration.ofMinutes(4))
        reviewer.username(TOKEN) shouldBe GATEWAY
        reviewer.username(expiring) shouldBe GATEWAY
        clock.advance(Duration.ofMinutes(1))
        shouldThrow<TokenReviewUnavailableException> { reviewer.username(expiring) }
        clock.advance(Duration.ofMinutes(10).minusSeconds(1))
        reviewer.username(TOKEN) shouldBe GATEWAY
        clock.advance(Duration.ofSeconds(1))
        shouldThrow<TokenReviewUnavailableException> { reviewer.username(TOKEN) }
    }

    @Test
    fun `an answer that never came is not kept as a refusal`() {
        status = null

        shouldThrow<TokenReviewUnavailableException> { reviewer.username(TOKEN) }

        status = accepted("ogcloud-controller")
        reviewer.username(TOKEN) shouldBe GATEWAY
    }

    @Test
    fun `calls that come together ask once`() {
        gate = CountDownLatch(1)
        val answers = ConcurrentLinkedQueue<String?>()
        val callers = List(8) { Thread.ofPlatform().start { answers += reviewer.username(TOKEN) } }
        runBlocking { eventually(5.seconds) { callers.all { it.state.name.endsWith("WAITING") } shouldBe true } }

        gate.countDown()
        callers.forEach(Thread::join)

        answers.toList() shouldBe List(8) { GATEWAY }
        calls.get() shouldBe 1
    }

    private fun accepted(audience: String) =
        """{"authenticated":true,"audiences":["$audience"],"user":{"username":"$GATEWAY"}}"""

    private companion object {
        const val GATEWAY = "system:serviceaccount:ogcloud:ogcloud-gateway"
        val TOKEN = token(Duration.ofHours(1))

        fun token(validFor: Duration): String {
            val claims = """{"exp":${T0.plus(validFor).epochSecond}}"""
            return "header.${Base64.getUrlEncoder().withoutPadding().encodeToString(claims.toByteArray())}.signature"
        }
    }
}
