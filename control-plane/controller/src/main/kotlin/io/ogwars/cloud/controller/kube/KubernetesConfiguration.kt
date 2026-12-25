package io.ogwars.cloud.controller.kube

import io.ogwars.cloud.domain.common.OutageDetector
import io.fabric8.kubernetes.client.Config
import io.fabric8.kubernetes.client.KubernetesClient
import io.fabric8.kubernetes.client.KubernetesClientBuilder
import io.fabric8.kubernetes.client.KubernetesClientException
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class KubernetesConfiguration {
    /** The pod's service account in the cluster, a kubeconfig elsewhere. */
    @Bean
    fun kubernetesConfig(): Config = Config.autoConfigure(null)

    @Bean(destroyMethod = "close")
    fun kubernetesClient(config: Config): KubernetesClient = KubernetesClientBuilder().withConfig(config).build()

    /** No answer at all has the code 0. */
    @Bean
    fun kubernetesOutages(): OutageDetector =
        OutageDetector { it is KubernetesClientException && (it.code !in ANSWERED || it.code == TOO_MANY_REQUESTS) }

    private companion object {
        val ANSWERED = 100..499
        const val TOO_MANY_REQUESTS = 429
    }
}
