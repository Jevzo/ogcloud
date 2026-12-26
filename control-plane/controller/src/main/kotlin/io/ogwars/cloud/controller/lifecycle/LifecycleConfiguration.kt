package io.ogwars.cloud.controller.lifecycle

import io.ogwars.cloud.controller.config.BedrockProperties
import io.ogwars.cloud.controller.config.LifecycleProperties
import io.ogwars.cloud.controller.config.PodProperties
import io.ogwars.cloud.controller.kube.PodSpecBuilder
import io.ogwars.cloud.domain.crashloop.CrashLoopPolicy
import io.ogwars.cloud.domain.network.RestartPlanner
import io.ogwars.cloud.domain.scaling.Autoscaler
import io.ogwars.cloud.domain.server.LifecyclePolicy
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class LifecycleConfiguration {
    @Bean
    fun lifecyclePolicy(properties: LifecycleProperties) = LifecyclePolicy(properties.timeouts)

    @Bean
    fun crashLoopPolicy(properties: LifecycleProperties) =
        CrashLoopPolicy(properties.crashLoop, properties.crashLoop.windowFor(properties.timeouts.starting))

    @Bean
    fun autoscaler() = Autoscaler()

    @Bean
    fun restartPlanner() = RestartPlanner()

    @Bean
    fun podSpecBuilder(
        properties: PodProperties,
        bedrock: BedrockProperties,
    ) = PodSpecBuilder(properties, bedrock)
}
