package io.ogwars.cloud.controller.kube

import io.fabric8.kubernetes.client.ConfigBuilder
import io.fabric8.kubernetes.client.KubernetesClient
import io.fabric8.kubernetes.client.KubernetesClientBuilder
import java.time.Duration

/** A client of its own that gives up early; the shared one answers a dead API server with minutes of retries. */
fun KubernetesClient.givingUpAfter(
    timeout: Duration,
    retries: Int = 0,
): KubernetesClient {
    val config =
        ConfigBuilder(configuration)
            .withRequestRetryBackoffLimit(retries)
            .withRequestTimeout(timeout.toMillis().toInt())
            .withConnectionTimeout(timeout.toMillis().toInt())
            .build()
    return KubernetesClientBuilder().withConfig(config).build()
}
