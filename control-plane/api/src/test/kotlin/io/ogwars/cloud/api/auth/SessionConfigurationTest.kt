package io.ogwars.cloud.api.auth

import io.ogwars.cloud.livestate.ValkeyProperties
import io.ogwars.cloud.livestate.ValkeySentinelCluster
import io.ogwars.cloud.livestate.ValkeyTls
import io.ogwars.cloud.service.TestTls
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.springframework.data.redis.connection.RedisPassword
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory
import org.springframework.data.redis.core.StringRedisTemplate
import java.util.Optional
import kotlin.time.Duration.Companion.seconds

class SessionConfigurationTest {
    @Test
    fun `logs in to Sentinels with the service's own user over TLS`() {
        val factory =
            SessionConfiguration().redisConnectionFactory(
                ValkeyProperties(
                    sentinel = ValkeyProperties.Sentinel("ogcloud", listOf("valkey-0:26379", "valkey-1:26379")),
                    username = "ogcloud-api",
                    password = "s3cret",
                    tls = ValkeyTls(TestTls.certificate.toString()),
                ),
            )

        val sentinels = factory.sentinelConfiguration
        sentinels?.sentinelUsername shouldBe "ogcloud-api"
        sentinels?.sentinelPassword shouldBe RedisPassword.of("s3cret")
        factory.isUseSsl shouldBe true
    }

    @Test
    fun `follows Sentinel to the new primary when the old one's machine goes silent`() {
        ValkeySentinelCluster().use { cluster ->
            val built = SessionConfiguration().redisConnectionFactory(cluster.properties)
            val reachable =
                object : LettuceClientConfiguration by built.clientConfiguration {
                    override fun getClientResources() = Optional.of(cluster.resources)
                }
            val factory = LettuceConnectionFactory(checkNotNull(built.sentinelConfiguration), reachable)
            factory.afterPropertiesSet()
            factory.start()
            try {
                val sessions = StringRedisTemplate(factory)
                sessions.opsForValue().set("probe", "ok")

                cluster.silencePrimary()

                runBlocking { eventually(60.seconds) { sessions.opsForValue().set("after", "ok") } }
            } finally {
                factory.destroy()
            }
        }
    }
}
