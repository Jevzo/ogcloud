package io.ogwars.cloud.livestate

import io.ogwars.cloud.domain.common.IdGenerator
import io.ogwars.cloud.domain.common.OutageDetector
import io.ogwars.cloud.domain.store.ChatMemory
import io.ogwars.cloud.domain.store.CrashFailureStore
import io.ogwars.cloud.domain.store.HeldMessageCounter
import io.ogwars.cloud.domain.store.LoadHistoryStore
import io.ogwars.cloud.domain.store.LockManager
import io.ogwars.cloud.domain.store.OneTimeStore
import io.ogwars.cloud.domain.store.ProblemStore
import io.ogwars.cloud.domain.store.RateLimiter
import io.ogwars.cloud.domain.store.ReadModelStore
import io.ogwars.cloud.domain.store.RotatedTokenStore
import io.ogwars.cloud.domain.store.ScalingCooldownStore
import io.ogwars.cloud.domain.store.ServerStateStore
import io.ogwars.cloud.domain.store.SessionStore
import io.ogwars.cloud.domain.store.UnsavedWorldStore
import io.ogwars.cloud.domain.store.UserPresence
import io.lettuce.core.RedisClient
import io.lettuce.core.resource.ClientResources
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean

/** The live-state ports on one shared Valkey connection (D-0074); the service provides the [IdGenerator]. */
@AutoConfiguration
@EnableConfigurationProperties(ValkeyProperties::class)
class LiveStateAutoConfiguration {
    @Bean(destroyMethod = "shutdown")
    fun valkeyResources(properties: ValkeyProperties): ClientResources =
        ValkeyConnections.resources(properties.toSettings()).build()

    @Bean(destroyMethod = "shutdown")
    fun valkeyClient(
        properties: ValkeyProperties,
        resources: ClientResources,
    ): RedisClient = ValkeyConnections.client(properties.toSettings(), resources)

    @Bean(destroyMethod = "close")
    fun valkeyConnection(client: RedisClient): ValkeyConnection = ValkeyConnections.open(client)

    @Bean
    fun valkeyOutages(): OutageDetector = ValkeyOutages

    @Bean
    fun serverStateStore(valkey: ValkeyConnection): ServerStateStore = ValkeyServerStateStore(valkey)

    @Bean
    fun sessionStore(valkey: ValkeyConnection): SessionStore = ValkeySessionStore(valkey)

    @Bean
    fun lockManager(
        valkey: ValkeyConnection,
        ids: IdGenerator,
    ): LockManager = ValkeyLockManager(valkey, ids)

    @Bean
    fun scalingCooldownStore(valkey: ValkeyConnection): ScalingCooldownStore = ValkeyScalingCooldownStore(valkey)

    @Bean
    fun crashFailureStore(valkey: ValkeyConnection): CrashFailureStore = ValkeyCrashFailureStore(valkey)

    @Bean
    fun heldMessageCounter(valkey: ValkeyConnection): HeldMessageCounter = ValkeyHeldMessageCounter(valkey)

    @Bean
    fun unsavedWorldStore(valkey: ValkeyConnection): UnsavedWorldStore = ValkeyUnsavedWorldStore(valkey)

    @Bean
    fun problemStore(valkey: ValkeyConnection): ProblemStore = ValkeyProblemStore(valkey)

    @Bean
    fun readModelStore(valkey: ValkeyConnection): ReadModelStore = ValkeyReadModelStore(valkey)

    @Bean
    fun loadHistoryStore(valkey: ValkeyConnection): LoadHistoryStore = ValkeyLoadHistoryStore(valkey)

    @Bean
    fun chatMemory(valkey: ValkeyConnection): ChatMemory = ValkeyChatMemory(valkey)

    @Bean
    fun userPresence(valkey: ValkeyConnection): UserPresence = ValkeyUserPresence(valkey)

    @Bean
    fun rotatedTokenStore(valkey: ValkeyConnection): RotatedTokenStore = ValkeyRotatedTokenStore(valkey)

    @Bean
    fun rateLimiter(valkey: ValkeyConnection): RateLimiter = ValkeyRateLimiter(valkey)

    @Bean
    fun oneTimeStore(valkey: ValkeyConnection): OneTimeStore = ValkeyOneTimeStore(valkey)
}
