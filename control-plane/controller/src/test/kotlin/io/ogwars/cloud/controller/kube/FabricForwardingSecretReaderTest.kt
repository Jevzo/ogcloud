package io.ogwars.cloud.controller.kube

import io.ogwars.cloud.controller.TestCluster
import io.ogwars.cloud.controller.config.PodProperties
import io.fabric8.kubernetes.api.model.SecretBuilder
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FabricForwardingSecretReaderTest {
    private val client = TestCluster.client()
    private val settings = PodProperties("ghcr.io/jevzo/ogcloud", "2.0.0", "gateway:9443", namespace = NAMESPACE)
    private val reader = FabricForwardingSecretReader(client, settings)

    init {
        TestCluster.createServerNamespace(NAMESPACE)
    }

    @AfterAll
    fun close() {
        client.close()
    }

    @Test
    fun `reads the tokens the Secrets Operator synced, once it has`() {
        reader.mountedTokens().shouldBeEmpty()

        sync("other" to "value")
        reader.mountedTokens().shouldBeEmpty()

        sync(FabricForwardingSecretReader.TOKENS_KEY to "old\n new \n\n")
        reader.mountedTokens() shouldBe listOf("old", "new")
    }

    private fun sync(entry: Pair<String, String>) {
        client
            .resource(
                SecretBuilder()
                    .withNewMetadata()
                    .withName(settings.forwardingSecret)
                    .withNamespace(NAMESPACE)
                    .endMetadata()
                    .withStringData<String, String>(mapOf(entry))
                    .build(),
            ).createOr { it.update() }
    }

    private companion object {
        const val NAMESPACE = "forwarding-secret"
    }
}
