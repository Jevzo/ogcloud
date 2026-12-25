package io.ogwars.cloud.controller.auth

import io.ogwars.cloud.controller.config.GrpcAuthProperties
import io.ogwars.cloud.controller.kube.givingUpAfter
import io.ogwars.cloud.domain.common.sha256Hex
import io.fabric8.kubernetes.api.model.authentication.TokenReviewBuilder
import io.fabric8.kubernetes.client.KubernetesClient
import org.springframework.stereotype.Component
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.ConcurrentHashMap

/** Resolves a projected service-account token to its Kubernetes username, or null when it is not valid for us. */
fun interface TokenReviewer {
    /** @throws TokenReviewUnavailableException when the API server gives no answer and no earlier one still counts */
    fun username(token: String): String?
}

/** Nobody could say whether the token is valid, which is no refusal: the caller may try again. */
class TokenReviewUnavailableException(
    cause: Throwable,
) : RuntimeException("The Kubernetes API gave no answer to a token review", cause)

/**
 * Asks the API server via TokenReview and caches answers briefly in a bounded LRU; only token hashes are kept in
 * memory. While the API server is away, a token it accepted stays valid for a while (D-0327). Anything that is not a
 * JWT is refused without asking.
 */
@Component
class KubernetesTokenReviewer(
    client: KubernetesClient,
    private val properties: GrpcAuthProperties,
    private val clock: Clock,
) : TokenReviewer,
    AutoCloseable {
    // A login has 5 seconds in all.
    private val client = client.givingUpAfter(REQUEST_TIMEOUT, retries = 1)
    private val running = ConcurrentHashMap<String, CompletableFuture<Review>>()
    private val cache =
        object : LinkedHashMap<String, Review>(MAX_ENTRIES, LOAD_FACTOR, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Review>) = size > MAX_ENTRIES
        }

    override fun username(token: String): String? {
        if (token.length > MAX_TOKEN_LENGTH || !JWT.matches(token)) return null
        val key = sha256Hex(token)
        val earlier = synchronized(cache) { cache[key] }
        if (earlier != null && clock.instant() < earlier.freshUntil) return earlier.username
        return shared(key) { review(token, earlier) }.username
    }

    override fun close() = client.close()

    /** Callers that ask about the same token at the same time share one request. */
    private fun shared(
        key: String,
        ask: () -> Review,
    ): Review {
        val mine = CompletableFuture<Review>()
        val other = running.putIfAbsent(key, mine)
        if (other == null) {
            try {
                val review = ask()
                synchronized(cache) { cache[key] = review }
                mine.complete(review)
            } catch (e: RuntimeException) {
                mine.completeExceptionally(e)
            } finally {
                running.remove(key)
            }
        }
        try {
            return (other ?: mine).join()
        } catch (e: CompletionException) {
            throw e.cause as? TokenReviewUnavailableException ?: e
        }
    }

    private fun review(
        token: String,
        earlier: Review?,
    ): Review {
        val now = clock.instant()
        val username =
            try {
                ask(token)
            } catch (e: RuntimeException) {
                if (earlier?.username == null || now >= earlier.usableUntil) throw TokenReviewUnavailableException(e)
                return earlier.copy(freshUntil = minOf(now + properties.outageRetry, earlier.usableUntil))
            }
        val usableUntil = listOfNotNull(now + properties.outageTtl, expiryOf(token)).min()
        return Review(username, minOf(now + properties.cacheTtl, usableUntil), usableUntil)
    }

    private fun ask(token: String): String? {
        val request =
            TokenReviewBuilder()
                .withNewSpec()
                .withToken(token)
                .withAudiences(properties.audience)
                .endSpec()
                .build()
        val answer =
            client
                .authentication()
                .v1()
                .tokenReviews()
                .create(request)
        val status = checkNotNull(answer.status) { "The token review came back without a status" }
        val accepted = status.authenticated == true && properties.audience in status.audiences.orEmpty()
        return if (accepted) status.user?.username else null
    }

    /** The token's own end; unverified, so it only ever shortens what the API server's answer is good for. */
    private fun expiryOf(token: String): Instant? =
        try {
            val claims = MAPPER.readTree(Base64.getUrlDecoder().decode(token.split('.')[1]))
            claims.path("exp").takeIf { it.isNumber }?.let { Instant.ofEpochSecond(it.asLong()) }
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: JacksonException) {
            null
        }

    /** An answer that needs no new one until [freshUntil]; until [usableUntil] it stands in for one that cannot be had. */
    private data class Review(
        val username: String?,
        val freshUntil: Instant,
        val usableUntil: Instant,
    )

    private companion object {
        const val MAX_ENTRIES = 1000
        const val LOAD_FACTOR = 0.75f
        const val MAX_TOKEN_LENGTH = 8192
        val REQUEST_TIMEOUT: Duration = Duration.ofMillis(1500)
        val JWT = Regex("^[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+$")
        val MAPPER: JsonMapper = JsonMapper.builder().build()
    }
}
