package io.ogwars.cloud.controller.kube

import io.fabric8.kubernetes.api.model.Status
import io.fabric8.kubernetes.client.KubernetesClientException
import io.kotest.matchers.collections.shouldContainExactly
import org.junit.jupiter.api.Test

class KubernetesOutagesTest {
    @Test
    fun `no answer, a server error and too many requests are outages, a refusal is not`() {
        val outages = KubernetesConfiguration().kubernetesOutages()

        val met = listOf(0, 429, 500, 503, 403, 404, 409, 422).filter { outages.isOutage(answered(it)) }

        met shouldContainExactly listOf(0, 429, 500, 503)
    }

    private fun answered(code: Int) =
        if (code ==
            0
        ) {
            KubernetesClientException("connection refused")
        } else {
            KubernetesClientException("no", code, Status())
        }
}
