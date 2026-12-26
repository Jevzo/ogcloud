package io.ogwars.cloud.livestate

import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.matchers.shouldBe
import io.lettuce.core.resource.ClientResources
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.testcontainers.containers.GenericContainer
import java.time.Duration
import kotlin.time.Duration.Companion.seconds

class ValkeyConnectionTest {
    @Test
    fun `authenticates with an ACL user`() {
        GenericContainer(VALKEY_IMAGE)
            .withExposedPorts(VALKEY_PORT)
            .withCommand(
                "valkey-server",
                "--user",
                "default",
                "off",
                "--user",
                "ogcloud",
                "on",
                ">s3cret",
                "~*",
                "&*",
                "+@all",
            ).use { container ->
                container.start()
                val endpoint = HostAndPort(container.host, container.getMappedPort(VALKEY_PORT))

                withConnection(
                    ValkeySettings(ValkeyTopology.Standalone(endpoint), username = "ogcloud", password = "s3cret"),
                ) {
                    it.sync().ping() shouldBe "PONG"
                }
                shouldThrowAny {
                    withConnection(
                        ValkeySettings(ValkeyTopology.Standalone(endpoint), username = "ogcloud", password = "wrong"),
                    ) {
                        it.sync().ping()
                    }
                }
            }
    }

    @Test
    fun `follows Sentinel to the new primary when the old one's machine goes silent`() {
        ValkeySentinelCluster().use { cluster ->
            withConnection(cluster.properties.toSettings(), cluster.resources) { connection ->
                connection.sync().set("probe", "ok".utf8())
                connection.sync().get("probe")?.utf8() shouldBe "ok"
                connection.sync().waitForReplication(1, REPLICATION_LIMIT.toMillis()) shouldBe 1

                cluster.silencePrimary()

                runBlocking {
                    eventually(60.seconds) { connection.sync().set("after", "ok".utf8()) shouldBe "OK" }
                }
                connection.sync().get("probe")?.utf8() shouldBe "ok"
            }
        }
    }

    // While Valkey's pods restart one after the other, a client may be connected to no Sentinel as the primary moves.
    @Test
    fun `finds the new primary although nobody announced it`() {
        ValkeySentinelCluster().use { cluster ->
            withConnection(cluster.properties.toSettings(), cluster.resources) { connection ->
                connection.sync().set("probe", "ok".utf8())
                cluster.silenceAnnouncements()

                cluster.silencePrimary()

                runBlocking {
                    eventually(60.seconds) { connection.sync().set("after", "ok".utf8()) shouldBe "OK" }
                }
            }
        }
    }

    private fun withConnection(
        settings: ValkeySettings,
        resources: ClientResources = ClientResources.create(),
        block: (ValkeyConnection) -> Unit,
    ) {
        val (client, connection) = ValkeyConnections.connect(settings, resources)
        try {
            block(connection)
        } finally {
            connection.close()
            client.shutdown()
        }
    }

    private companion object {
        val REPLICATION_LIMIT: Duration = Duration.ofSeconds(1)
    }
}
